package com.openlyricscast.core;

import com.openlyricscast.core.Models.ProjectionState;
import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Embedded HTTP/1.1 REST + RFC 6455 WebSocket + UDP LAN Discovery server hosted on Android TV / TV Box.
 */
public final class LyricsTvServer {

    public static final int DEFAULT_PORT = 8765;
    public static final int DISCOVERY_UDP_PORT = 8766;
    private static final String WS_MAGIC_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";

    public interface StaticAssetLoader {
        byte[] load(String name) throws IOException;
    }

    public interface LocalProjectionListener {
        void onStateChanged(String jsonPayload);
    }

    private final SongRepository repo;
    private final StaticAssetLoader assetLoader;
    private final ProjectionState state = new ProjectionState();
    private long stateVersion = 1L;
    private final Map<String, Boolean> recentCmdIds = new LinkedHashMap<String, Boolean>(64, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > 64;
        }
    };
    private final Set<WsClient> wsClients = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private final ExecutorService pool = new ThreadPoolExecutor(8, 48, 60L, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64));

    private volatile LocalProjectionListener localListener;
    private volatile String advertisedIp = "127.0.0.1";
    private volatile String cachedQrUrl = "";
    private volatile String cachedQrSvg = "";
    private volatile int port;
    private volatile boolean running = false;
    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;

    public LyricsTvServer(SongRepository repo, StaticAssetLoader assetLoader, int port) {
        this.repo = repo;
        this.assetLoader = assetLoader;
        this.port = port;
        this.state.groupName = repo.getGroupName();
    }

    public void setLocalProjectionListener(LocalProjectionListener listener) {
        this.localListener = listener;
    }

    public void setAdvertisedIp(String ip) {
        if (ip != null && !ip.trim().isEmpty()) {
            this.advertisedIp = ip.trim();
        }
    }

    public String getAdvertisedIp() {
        return advertisedIp;
    }

    public int getPort() {
        return port;
    }

    public String getMode() {
        synchronized (state) {
            return state.mode;
        }
    }

    public void start() throws IOException {
        start(true);
    }

    public void start(boolean enableUdpDiscovery) throws IOException {
        if (running) return;
        serverSocket = new ServerSocket(port);
        this.port = serverSocket.getLocalPort();
        running = true;

        Thread acceptThread = new Thread(this::acceptLoop, "LyricsTvServer-Accept");
        acceptThread.setDaemon(true);
        acceptThread.start();

        if (enableUdpDiscovery) {
            Thread udpThread = new Thread(this::udpDiscoveryLoop, "LyricsTvServer-UDP");
            udpThread.setDaemon(true);
            udpThread.start();
        }
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (IOException ignored) {}
        try { if (udpSocket != null) udpSocket.close(); } catch (Exception ignored) {}
        for (WsClient client : wsClients) {
            client.close();
        }
        wsClients.clear();
        pool.shutdownNow();
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket sock = serverSocket.accept();
                sock.setTcpNoDelay(true);
                try {
                    pool.submit(() -> handleConnection(sock));
                } catch (RejectedExecutionException re) {
                    try { sock.close(); } catch (IOException ignored) {}
                }
            } catch (IOException e) {
                if (!running) break;
            }
        }
    }

    private void udpDiscoveryLoop() {
        try {
            udpSocket = new DatagramSocket(DISCOVERY_UDP_PORT, InetAddress.getByName("0.0.0.0"));
            udpSocket.setBroadcast(true);
            byte[] buf = new byte[2048];
            while (running) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                udpSocket.receive(pkt);
                String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8).trim();
                if (msg.startsWith("OLC_DISCOVER")) {
                    String cell;
                    synchronized (state) {
                        cell = state.groupName;
                    }
                    String reply = "OLC_TV|" + advertisedIp + "|" + port + "|" + cell;
                    byte[] out = reply.getBytes(StandardCharsets.UTF_8);
                    DatagramPacket resp = new DatagramPacket(out, out.length, pkt.getAddress(), pkt.getPort());
                    udpSocket.send(resp);
                } else if (msg.startsWith("OLC_CMD|")) {
                    String json = msg.substring("OLC_CMD|".length()).trim();
                    if (!json.isEmpty()) {
                        try {
                            Map<String, Object> cmd = JsonUtil.parseObject(json);
                            applyFastCommandAndBroadcast(cmd);
                        } catch (Exception ignored) {}
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void handleConnection(Socket sock) {
        boolean upgradedToWs = false;
        try {
            sock.setSoTimeout(30000);
            InputStream in = new BufferedInputStream(sock.getInputStream(), 8192);
            OutputStream out = new BufferedOutputStream(sock.getOutputStream(), 8192);

            String headerBlock = readHeaders(in);
            if (headerBlock == null || headerBlock.isEmpty()) {
                return;
            }

            String[] lines = headerBlock.split("\r\n");
            String[] reqLine = lines[0].split(" ");
            if (reqLine.length < 2) {
                return;
            }
            String method = reqLine[0].toUpperCase(Locale.ROOT);
            String rawTarget = reqLine[1];

            Map<String, String> headers = new LinkedHashMap<>();
            for (int i = 1; i < lines.length; i++) {
                int colon = lines[i].indexOf(':');
                if (colon > 0) {
                    headers.put(
                        lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT),
                        lines[i].substring(colon + 1).trim()
                    );
                }
            }

            String path = rawTarget;
            String query = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                path = rawTarget.substring(0, qIdx);
                query = rawTarget.substring(qIdx + 1);
            }

            // WebSocket upgrade check
            String upgrade = headers.get("upgrade");
            if (upgrade != null && upgrade.equalsIgnoreCase("websocket")) {
                boolean isTvRole = "tv".equalsIgnoreCase(parseQueryParam(query, "role"));
                upgradedToWs = true;
                sock.setSoTimeout(0);
                handleWebSocket(sock, in, out, headers, isTvRole);
                return;
            }

            // Handle CORS preflight
            if ("OPTIONS".equals(method)) {
                writeHttp(out, 204, "text/plain; charset=utf-8", new byte[0]);
                return;
            }

            // Read Content-Length body if present
            byte[] bodyBytes = new byte[0];
            String clStr = headers.get("content-length");
            if (clStr != null) {
                int cl;
                try {
                    cl = Integer.parseInt(clStr.trim());
                } catch (NumberFormatException nfe) {
                    writeJson(out, 400, JsonUtil.mapOf("ok", false, "error", "Content-Length inválido."));
                    return;
                }
                if (cl < 0 || cl > 16 * 1024 * 1024) {
                    writeJson(out, 400, JsonUtil.mapOf("ok", false, "error", "Imagem muito grande (limite de 16 MB)."));
                    return;
                }
                if (cl > 0) {
                    bodyBytes = readExact(in, cl);
                }
            }
            String body = new String(bodyBytes, StandardCharsets.UTF_8);

            routeHttp(out, method, path, query, body);
        } catch (Throwable ignored) {
        } finally {
            if (!upgradedToWs) {
                try { sock.close(); } catch (IOException ignored2) {}
            }
        }
    }

    private void routeHttp(OutputStream out, String method, String path, String query, String body) throws IOException {
        try {
            if ("GET".equals(method) && ("/".equals(path) || "/remote".equals(path) || "/remote.html".equals(path))) {
                byte[] html = assetLoader != null ? assetLoader.load("remote.html") : "<h1>OpenLyrics Cast Remote</h1>".getBytes(StandardCharsets.UTF_8);
                writeHttp(out, 200, "text/html; charset=utf-8", html);
                return;
            }
            if ("GET".equals(method) && ("/tv".equals(path) || "/tv.html".equals(path))) {
                byte[] html = assetLoader != null ? assetLoader.load("tv.html") : "<h1>OpenLyrics Cast TV</h1>".getBytes(StandardCharsets.UTF_8);
                writeHttp(out, 200, "text/html; charset=utf-8", html);
                return;
            }
            if ("GET".equals(method) && "/api/ping".equals(path)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ok", true);
                m.put("app", "OpenLyrics Cast");
                m.put("version", "1.0.0");
                synchronized (state) { m.put("groupName", state.groupName); }
                m.put("ip", advertisedIp);
                m.put("port", port);
                m.put("clients", countRemoteClients());
                writeJson(out, 200, m);
                return;
            }
            if ("GET".equals(method) && "/api/state".equals(path)) {
                writeJson(out, 200, buildFullPayload("STATE_SNAPSHOT"));
                return;
            }
            if ("POST".equals(method) && "/api/projection".equals(path)) {
                Map<String, Object> req = body.isEmpty() ? Collections.emptyMap() : JsonUtil.parseObject(body);
                Map<String, Object> payload = applyFastCommandAndBroadcast(req);
                writeJson(out, 200, payload);
                return;
            }
            if ("POST".equals(method) && "/api/songs".equals(path)) {
                Map<String, Object> req = JsonUtil.parseObject(body);
                Song song = Song.fromMap(req);
                String prevActiveStanzaId = "";
                synchronized (state) {
                    if (song.id != null && song.id.equals(state.activeSongId)) {
                        Song before = repo.findById(state.activeSongId);
                        if (before != null && state.activeStanzaIndex >= 0 && state.activeStanzaIndex < before.stanzas.size()) {
                            prevActiveStanzaId = before.stanzas.get(state.activeStanzaIndex).id;
                        }
                    }
                }
                Song saved = repo.upsertSong(song);
                synchronized (state) {
                    if (saved.id.equals(state.activeSongId)) {
                        if (saved.stanzas.isEmpty()) {
                            state.activeStanzaIndex = 0;
                            if (ProjectionState.MODE_LIVE.equals(state.mode)) {
                                state.mode = ProjectionState.MODE_IDLE;
                            }
                        } else {
                            int matchedIdx = -1;
                            if (prevActiveStanzaId != null && !prevActiveStanzaId.isEmpty()) {
                                for (int i = 0; i < saved.stanzas.size(); i++) {
                                    if (prevActiveStanzaId.equals(saved.stanzas.get(i).id)) {
                                        matchedIdx = i;
                                        break;
                                    }
                                }
                            }
                            if (matchedIdx >= 0) {
                                state.activeStanzaIndex = matchedIdx;
                            } else {
                                state.activeStanzaIndex = Math.max(0, Math.min(saved.stanzas.size() - 1, state.activeStanzaIndex));
                            }
                        }
                    }
                    stateVersion++;
                }
                Map<String, Object> payload = buildFullPayload("LIBRARY_UPDATE");
                payload.put("savedSong", saved.toMap());
                broadcast(JsonUtil.stringify(payload));
                writeJson(out, 200, payload);
                return;
            }
            if ("POST".equals(method) && "/api/songs/setlist".equals(path)) {
                Map<String, Object> req = JsonUtil.parseObject(body);
                String id = JsonUtil.getString(req, "id", "");
                boolean inSetlist = JsonUtil.getBoolean(req, "inSetlist", true);
                repo.setInSetlist(id, inSetlist);
                synchronized (state) { stateVersion++; }
                Map<String, Object> payload = buildFullPayload("LIBRARY_UPDATE");
                broadcast(JsonUtil.stringify(payload));
                writeJson(out, 200, payload);
                return;
            }
            if ("DELETE".equals(method) && "/api/songs".equals(path)) {
                String id = parseQueryParam(query, "id");
                repo.deleteSong(id);
                synchronized (state) {
                    if (id.equals(state.activeSongId)) {
                        state.activeSongId = "";
                        state.activeStanzaIndex = 0;
                        state.mode = ProjectionState.MODE_IDLE;
                    }
                    stateVersion++;
                }
                Map<String, Object> payload = buildFullPayload("LIBRARY_UPDATE");
                broadcast(JsonUtil.stringify(payload));
                writeJson(out, 200, payload);
                return;
            }
            if ("GET".equals(method) && "/api/online-search".equals(path)) {
                String q = parseQueryParam(query, "q");
                List<Map<String, Object>> results = LetrasSearchClient.search(q);
                writeJson(out, 200, JsonUtil.mapOf("ok", true, "results", results));
                return;
            }
            if ("POST".equals(method) && "/api/online-lyrics".equals(path)) {
                Map<String, Object> req = JsonUtil.parseObject(body);
                Song song = LetrasSearchClient.fetchLyrics(
                    JsonUtil.getString(req, "provider", "letras"),
                    JsonUtil.getString(req, "dns", ""),
                    JsonUtil.getString(req, "slug", ""),
                    JsonUtil.getString(req, "title", ""),
                    JsonUtil.getString(req, "artist", ""),
                    JsonUtil.getString(req, "plainLyrics", "")
                );
                writeJson(out, 200, JsonUtil.mapOf("ok", true, "song", song.toMap()));
                return;
            }
            if ("POST".equals(method) && "/api/clean-text".equals(path)) {
                Map<String, Object> req = JsonUtil.parseObject(body);
                String raw = JsonUtil.getString(req, "rawText", "");
                List<Stanza> stanzas = LyricsCleaner.parseAndCleanToStanzas(raw);
                List<Object> list = new ArrayList<>();
                for (Stanza s : stanzas) list.add(s.toMap());
                writeJson(out, 200, JsonUtil.mapOf("ok", true, "stanzas", list));
                return;
            }
            if ("POST".equals(method) && "/api/ocr".equals(path)) {
                Map<String, Object> req = JsonUtil.parseObject(body);
                Song song = GeminiOcrClient.extractFromSheetImage(
                    JsonUtil.getString(req, "imageBase64", ""),
                    JsonUtil.getString(req, "mimeType", "image/jpeg"),
                    JsonUtil.getString(req, "apiKey", "")
                );
                writeJson(out, 200, JsonUtil.mapOf("ok", true, "song", song.toMap()));
                return;
            }

            writeJson(out, 404, JsonUtil.mapOf("ok", false, "error", "Endpoint não encontrado: " + path));
        } catch (Throwable ex) {
            String errMsg;
            if (ex instanceof OutOfMemoryError) {
                errMsg = "Memória insuficiente na TV para processar a imagem.";
            } else if (ex.getMessage() != null && !ex.getMessage().isEmpty()) {
                errMsg = ex.getMessage();
            } else {
                errMsg = "Erro interno";
            }
            writeJson(out, 400, JsonUtil.mapOf("ok", false, "error", errMsg));
        }
    }

    private Map<String, Object> applyFastCommandAndBroadcast(Map<String, Object> cmd) {
        String prevSongId;
        String newSongId;
        boolean applied;
        synchronized (state) {
            prevSongId = state.activeSongId;
            applied = applyProjectionCommand(cmd);
            newSongId = state.activeSongId;
        }
        boolean songChanged = !newSongId.equals(prevSongId);
        String action = JsonUtil.getString(cmd, "action", "");
        boolean includeActiveSong = songChanged || "selectSong".equals(action);
        Map<String, Object> payload = buildFastPayload("STATE_UPDATE", includeActiveSong);
        if (applied) {
            broadcast(JsonUtil.stringify(payload));
        }
        return payload;
    }

    public boolean applyProjectionCommand(Map<String, Object> cmd) {
        synchronized (state) {
            String cmdId = JsonUtil.getString(cmd, "cmdId", "").trim();
            if (!cmdId.isEmpty()) {
                if (recentCmdIds.containsKey(cmdId)) {
                    return false;
                }
                recentCmdIds.put(cmdId, Boolean.TRUE);
            }

            if (cmd.containsKey("groupName") || cmd.containsKey("cellName")) {
                String gn = JsonUtil.getString(cmd, "groupName", JsonUtil.getString(cmd, "cellName", "")).trim();
                if (!gn.isEmpty()) {
                    state.groupName = gn;
                    repo.setGroupName(gn);
                }
            }
            if (false) {
                String cn = JsonUtil.getString(cmd, "groupName", "").trim();
                if (!cn.isEmpty()) {
                    state.groupName = cn;
                    repo.setGroupName(cn);
                }
            }
            if (cmd.containsKey("fontScale")) {
                state.fontScale = ProjectionState.clampFontScale(JsonUtil.getDouble(cmd, "fontScale", state.fontScale));
            }
            if (cmd.containsKey("fontDelta")) {
                state.fontScale = ProjectionState.clampFontScale(state.fontScale + JsonUtil.getDouble(cmd, "fontDelta", 0.0));
            }
            String action = JsonUtil.getString(cmd, "action", "");
            if ("tapStanza".equals(action)) {
                String songId = JsonUtil.getString(cmd, "songId", state.activeSongId);
                if (!songId.isEmpty()) state.activeSongId = songId;
                state.activeStanzaIndex = JsonUtil.getInt(cmd, "index", 0);
                state.mode = ProjectionState.MODE_LIVE;
            } else if ("selectSong".equals(action)) {
                String songId = JsonUtil.getString(cmd, "songId", "");
                if (!songId.isEmpty()) {
                    state.activeSongId = songId;
                    state.activeStanzaIndex = JsonUtil.getInt(cmd, "index", 0);
                    if (JsonUtil.getBoolean(cmd, "goLive", false)) {
                        state.mode = ProjectionState.MODE_LIVE;
                    }
                }
            } else if ("step".equals(action)) {
                int delta = JsonUtil.getInt(cmd, "delta", 0);
                Song s = repo.findById(state.activeSongId);
                if (s != null && !s.stanzas.isEmpty()) {
                    int next = Math.max(0, Math.min(s.stanzas.size() - 1, state.activeStanzaIndex + delta));
                    state.activeStanzaIndex = next;
                    state.mode = ProjectionState.MODE_LIVE;
                }
            } else if ("jumpChorus".equals(action)) {
                Song s = repo.findById(state.activeSongId);
                if (s != null && !s.stanzas.isEmpty()) {
                    for (int i = 0; i < s.stanzas.size(); i++) {
                        String lbl = s.stanzas.get(i).label.toLowerCase(Locale.ROOT);
                        if (lbl.contains("refr") || lbl.contains("coro") || lbl.contains("chorus")) {
                            state.activeStanzaIndex = i;
                            state.mode = ProjectionState.MODE_LIVE;
                            break;
                        }
                    }
                }
            } else if ("setMode".equals(action)) {
                state.mode = JsonUtil.getString(cmd, "mode", ProjectionState.MODE_IDLE);
            }

            // Allow direct fields too for REST convenience
            if (cmd.containsKey("activeSongId")) {
                state.activeSongId = JsonUtil.getString(cmd, "activeSongId", state.activeSongId);
            }
            if (cmd.containsKey("activeStanzaIndex")) {
                state.activeStanzaIndex = JsonUtil.getInt(cmd, "activeStanzaIndex", state.activeStanzaIndex);
            }
            if (cmd.containsKey("mode")) {
                state.mode = JsonUtil.getString(cmd, "mode", state.mode);
            }

            // Clamp stanza index cleanly against active song
            Song active = repo.findById(state.activeSongId);
            if (active == null || active.stanzas.isEmpty()) {
                state.activeStanzaIndex = 0;
                if (ProjectionState.MODE_LIVE.equals(state.mode)) {
                    state.mode = ProjectionState.MODE_IDLE;
                }
            } else {
                state.activeStanzaIndex = Math.max(0, Math.min(active.stanzas.size() - 1, state.activeStanzaIndex));
            }
            stateVersion++;
            return true;
        }
    }

    private String getQrSvg(String connectUrl) {
        if (connectUrl == null || connectUrl.isEmpty()) return "";
        if (connectUrl.equals(cachedQrUrl) && !cachedQrSvg.isEmpty()) {
            return cachedQrSvg;
        }
        String svg = QrSvgGenerator.generateSvg(connectUrl, "#030A24", "#FFFFFF");
        cachedQrUrl = connectUrl;
        cachedQrSvg = svg;
        return svg;
    }

    public Map<String, Object> buildFastPayload(String type, boolean includeActiveSong) {
        Map<String, Object> stateMap;
        Song activeSong = null;
        long seq;
        synchronized (state) {
            stateMap = state.toMap();
            seq = stateVersion;
            if (includeActiveSong) {
                activeSong = repo.findById(state.activeSongId);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("ok", true);
        payload.put("seq", seq);
        payload.put("state", stateMap);
        if (includeActiveSong) {
            payload.put("activeSong", activeSong == null ? null : activeSong.toMap());
        }
        payload.put("clients", countRemoteClients());
        return payload;
    }

    public Map<String, Object> buildFullPayload(String type) {
        List<Song> allSongs = repo.getAllSongs();
        List<Object> songMaps = new ArrayList<>(allSongs.size());
        for (Song s : allSongs) songMaps.add(s.toMap());

        Map<String, Object> stateMap;
        Song activeSong;
        long seq;
        synchronized (state) {
            stateMap = state.toMap();
            seq = stateVersion;
            activeSong = repo.findById(state.activeSongId);
        }

        String connectUrl = "http://" + advertisedIp + ":" + port + "/";
        String qrSvg = getQrSvg(connectUrl);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", type);
        payload.put("ok", true);
        payload.put("seq", seq);
        payload.put("state", stateMap);
        payload.put("activeSong", activeSong == null ? null : activeSong.toMap());
        payload.put("songs", songMaps);
        payload.put("ip", advertisedIp);
        payload.put("port", port);
        payload.put("connectUrl", connectUrl);
        payload.put("qrSvg", qrSvg);
        payload.put("clients", countRemoteClients());
        return payload;
    }

    private int countRemoteClients() {
        int count = 0;
        for (WsClient c : wsClients) {
            if (!c.isTvRole) count++;
        }
        return count;
    }

    public void broadcastState(String type) {
        synchronized (state) { stateVersion++; }
        broadcast(JsonUtil.stringify(buildFullPayload(type)));
    }

    private void broadcast(String json) {
        LocalProjectionListener listener = this.localListener;
        if (listener != null) {
            try {
                listener.onStateChanged(json);
            } catch (Exception ignored) {}
        }

        List<WsClient> remotes = null;
        for (WsClient client : wsClients) {
            if (client.isTvRole) {
                if (!client.sendText(json)) {
                    wsClients.remove(client);
                    client.close();
                }
            } else {
                if (remotes == null) remotes = new ArrayList<>();
                remotes.add(client);
            }
        }
        if (remotes != null) {
            for (WsClient client : remotes) {
                client.enqueueText(json, pool, wsClients);
            }
        }
    }

    private void handleWebSocket(Socket sock, InputStream in, OutputStream out, Map<String, String> headers, boolean isTvRole) throws Exception {
        String key = headers.get("sec-websocket-key");
        if (key == null || key.isEmpty()) {
            sock.close();
            return;
        }
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        byte[] hash = sha1.digest((key + WS_MAGIC_GUID).getBytes(StandardCharsets.US_ASCII));
        String accept = Base64.getEncoder().encodeToString(hash);

        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
            + "Upgrade: websocket\r\n"
            + "Connection: Upgrade\r\n"
            + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        WsClient client = new WsClient(sock, out, isTvRole);
        wsClients.add(client);
        // Immediately notify everyone about connected count + push snapshot to new client
        broadcastState("CLIENT_JOINED");

        try {
            while (running && !sock.isClosed()) {
                WsFrame frame = readWsFrame(in);
                if (frame == null) break;
                if (frame.opcode == 0x8) { // Close
                    break;
                } else if (frame.opcode == 0x9) { // Ping -> Pong
                    client.sendRawFrame(0xA, frame.payload);
                } else if (frame.opcode == 0x1 || frame.opcode == 0x0) { // Text
                    String msg = new String(frame.payload, StandardCharsets.UTF_8);
                    try {
                        Map<String, Object> cmd = JsonUtil.parseObject(msg);
                        String type = JsonUtil.getString(cmd, "type", "");
                        if ("PING".equals(type)) {
                            client.sendText(JsonUtil.stringify(JsonUtil.mapOf("type", "PONG")));
                        } else {
                            applyFastCommandAndBroadcast(cmd);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        } finally {
            wsClients.remove(client);
            client.close();
            if (running) {
                synchronized (state) { stateVersion++; }
                broadcast(JsonUtil.stringify(buildFastPayload("CLIENT_LEFT", false)));
            }
        }
    }

    private static WsFrame readWsFrame(InputStream in) throws IOException {
        int b1 = in.read();
        if (b1 == -1) return null;
        int b2 = in.read();
        if (b2 == -1) return null;

        int opcode = b1 & 0x0F;
        boolean masked = (b2 & 0x80) != 0;
        long len = b2 & 0x7F;
        if (len == 126) {
            byte[] ext = readExact(in, 2);
            len = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
        } else if (len == 127) {
            byte[] ext = readExact(in, 8);
            len = 0;
            for (int i = 0; i < 8; i++) {
                len = (len << 8) | (ext[i] & 0xFF);
            }
        }
        if (len < 0 || len > 8 * 1024 * 1024) {
            throw new IOException("WebSocket frame too large: " + len);
        }
        byte[] mask = masked ? readExact(in, 4) : null;
        byte[] payload = readExact(in, (int) len);
        if (masked) {
            for (int i = 0; i < payload.length; i++) {
                payload[i] ^= mask[i & 3];
            }
        }
        return new WsFrame(opcode, payload);
    }

    private static String readHeaders(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int state = 0;
        int b;
        while ((b = in.read()) != -1) {
            buf.write(b);
            if (state == 0 && b == '\r') state = 1;
            else if (state == 1 && b == '\n') state = 2;
            else if (state == 2 && b == '\r') state = 3;
            else if (state == 3 && b == '\n') break;
            else state = (b == '\r') ? 1 : 0;
            if (buf.size() > 32768) break;
        }
        return buf.toString(StandardCharsets.ISO_8859_1.name());
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n == -1) throw new EOFException("Unexpected EOF");
            off += n;
        }
        return out;
    }

    private static void writeJson(OutputStream out, int code, Object obj) throws IOException {
        writeHttp(out, code, "application/json; charset=utf-8", JsonUtil.stringify(obj).getBytes(StandardCharsets.UTF_8));
    }

    private static void writeHttp(OutputStream out, int code, String contentType, byte[] body) throws IOException {
        String statusText = code == 200 ? "OK" : (code == 204 ? "No Content" : (code == 404 ? "Not Found" : "Bad Request"));
        String header = "HTTP/1.1 " + code + " " + statusText + "\r\n"
            + "Content-Type: " + contentType + "\r\n"
            + "Content-Length: " + body.length + "\r\n"
            + "Access-Control-Allow-Origin: *\r\n"
            + "Access-Control-Allow-Methods: GET, POST, DELETE, OPTIONS\r\n"
            + "Access-Control-Allow-Headers: Content-Type\r\n"
            + "Access-Control-Allow-Private-Network: true\r\n"
            + "Cache-Control: no-store\r\n"
            + "Connection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static String parseQueryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                try {
                    String k = URLDecoder.decode(pair.substring(0, eq), "UTF-8");
                    if (key.equals(k)) {
                        return URLDecoder.decode(pair.substring(eq + 1), "UTF-8");
                    }
                } catch (Exception ignored) {}
            }
        }
        return "";
    }

    private static final class WsFrame {
        final int opcode;
        final byte[] payload;

        WsFrame(int opcode, byte[] payload) {
            this.opcode = opcode;
            this.payload = payload;
        }
    }

    private static final class WsClient {
        final Socket sock;
        final OutputStream out;
        final boolean isTvRole;
        final ConcurrentLinkedQueue<String> sendQueue = new ConcurrentLinkedQueue<>();
        final AtomicBoolean draining = new AtomicBoolean(false);

        WsClient(Socket sock, OutputStream out, boolean isTvRole) {
            this.sock = sock;
            this.out = out;
            this.isTvRole = isTvRole;
        }

        void enqueueText(String text, ExecutorService pool, Set<WsClient> wsClients) {
            if (sock.isClosed()) {
                wsClients.remove(this);
                return;
            }
            if (sendQueue.size() > 32) {
                sendQueue.poll();
            }
            sendQueue.offer(text);
            scheduleDrain(pool, wsClients);
        }

        private void scheduleDrain(ExecutorService pool, Set<WsClient> wsClients) {
            if (draining.compareAndSet(false, true)) {
                try {
                    pool.submit(() -> {
                        try {
                            String msg;
                            while (!sock.isClosed() && (msg = sendQueue.poll()) != null) {
                                if (!sendText(msg)) {
                                    wsClients.remove(this);
                                    close();
                                    return;
                                }
                            }
                        } finally {
                            draining.set(false);
                            if (!sock.isClosed() && !sendQueue.isEmpty()) {
                                scheduleDrain(pool, wsClients);
                            }
                        }
                    });
                } catch (Exception ignored) {
                    draining.set(false);
                }
            }
        }

        boolean sendText(String text) {
            return sendRawFrame(0x1, text.getBytes(StandardCharsets.UTF_8));
        }

        synchronized boolean sendRawFrame(int opcode, byte[] payload) {
            if (sock.isClosed()) return false;
            try {
                ByteArrayOutputStream frame = new ByteArrayOutputStream(payload.length + 10);
                frame.write(0x80 | (opcode & 0x0F));
                if (payload.length <= 125) {
                    frame.write(payload.length);
                } else if (payload.length <= 65535) {
                    frame.write(126);
                    frame.write((payload.length >>> 8) & 0xFF);
                    frame.write(payload.length & 0xFF);
                } else {
                    frame.write(127);
                    long len = payload.length;
                    for (int i = 7; i >= 0; i--) {
                        frame.write((int) ((len >>> (i * 8)) & 0xFF));
                    }
                }
                frame.write(payload);
                out.write(frame.toByteArray());
                out.flush();
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        void close() {
            sendQueue.clear();
            try { sock.close(); } catch (IOException ignored) {}
        }
    }
}

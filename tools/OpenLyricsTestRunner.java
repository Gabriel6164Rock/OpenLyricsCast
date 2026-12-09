import com.openlyricscast.core.GeminiOcrClient;
import com.openlyricscast.core.LyricsTvServer;
import com.openlyricscast.core.JsonUtil;
import com.openlyricscast.core.LetrasSearchClient;
import com.openlyricscast.core.LyricsCleaner;
import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import com.openlyricscast.core.QrSvgGenerator;
import com.openlyricscast.core.SongRepository;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Automated unit and integration test suite for OpenLyrics Cast shared-core.
 */
public final class OpenLyricsTestRunner {

    public static void main(String[] args) throws Exception {
        testJsonRoundTrip();
        testLyricsCleanerStripsChordsAndPreservesLyrics();
        testQrSvgGenerator();
        testMultiPhoneServerSyncAndWebSockets();
        testLowLatencyProjectionPaths();
        testOnlineLyricsSearchAndFetch();
        testGeminiOcrClientAndServerEndpoint();
        System.out.println("ALL OPENLYRICS CAST TESTS PASSED (7/7).");
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("Assertion failed: " + msg);
        }
    }

    private static void testJsonRoundTrip() {
        Song original = new Song(
            "id-1",
            "OpenLyrics Cast — \"Bondade\"",
            "Isaías Saad\nAo Vivo",
            "letras",
            true,
            123456789L,
            Arrays.asList(
                new Stanza("s1", "Verso 1", "Te amo, Deus\nTua graça nunca falha"),
                new Stanza("s2", "Refrão", "Eu cantarei da bondade de Deus")
            )
        );
        String json = JsonUtil.stringify(original.toMap());
        Map<String, Object> parsedMap = JsonUtil.parseObject(json);
        Song restored = Song.fromMap(parsedMap);

        assertTrue(original.title.equals(restored.title), "Title mismatch: " + restored.title);
        assertTrue(original.artist.equals(restored.artist), "Artist mismatch");
        assertTrue(restored.stanzas.size() == 2, "Stanza count mismatch");
        assertTrue("Refrão".equals(restored.stanzas.get(1).label), "Label mismatch");
        assertTrue(restored.stanzas.get(0).text.contains("Tua graça"), "Accent mismatch");
        System.out.println("[PASS] Test 1: JsonUtil & Models UTF-8 round-trip");
    }

    private static void testLyricsCleanerStripsChordsAndPreservesLyrics() {
        String messy = ""
            + "Tom: G\n"
            + "[Intro] G  D/F#  Em7  C9\n"
            + "E|--3--2--0--|\n\n"
            + "G          D/F#\n"
            + "[G]Te amo, [C9]Deus\n"
            + "Em7            C9\n"
            + "A graça de Deus me alcançou (2x)\n"
            + "Am7   G/B   C9   D4  D\n"
            + "E cantarei pra sempre\n\n"
            + "[Refrão]\n"
            + "G        D/F#      Em7\n"
            + "Teu amor nunca me deixou\n"
            + "C9             G\n"
            + "Tua bondade me seguirá\n"
            + "D/F#           Em7\n"
            + "Todos os dias da minha vida\n"
            + "C9               G\n"
            + "Eu cantarei da bondade de Deus\n"
            + "D/F#           Em7\n"
            + "Mais uma linha extra cinco\n"
            + "C9               G\n"
            + "Mais uma linha extra seis\n";

        List<Stanza> stanzas = LyricsCleaner.parseAndCleanToStanzas(messy);
        assertTrue(stanzas.size() >= 3, "Expected oversized chorus to split cleanly, got " + stanzas.size());

        StringBuilder all = new StringBuilder();
        for (Stanza s : stanzas) {
            int lineCount = s.text.split("\n").length;
            assertTrue(lineCount <= 5, "Stanza exceeds 5 lines: " + lineCount);
            all.append(s.text).append('\n');
        }
        String combined = all.toString();
        assertTrue(!combined.contains("D/F#"), "Chord D/F# leaked into lyrics");
        assertTrue(!combined.contains("Em7"), "Chord Em7 leaked into lyrics");
        assertTrue(!combined.contains("Am7"), "Chord Am7 leaked into lyrics");
        assertTrue(!combined.contains("[G]"), "Inline chord [G] leaked into lyrics");
        assertTrue(!combined.contains("[C9]"), "Inline chord [C9] leaked into lyrics");
        assertTrue(!combined.contains("Tom:"), "Tom header leaked into lyrics");
        assertTrue(!combined.contains("Intro"), "Intro marker leaked into lyrics");
        assertTrue(!combined.contains("--3--"), "Tablature leaked into lyrics");
        assertTrue(!combined.contains("(2x)"), "Repeat tag leaked into lyrics");

        assertTrue(combined.contains("Te amo, Deus"), "Lyric line lost");
        assertTrue(combined.contains("A graça de Deus me alcançou"), "Lyric starting with A lost");
        assertTrue(combined.contains("E cantarei pra sempre"), "Lyric starting with E lost");
        assertTrue("Refrão".equals(stanzas.get(1).label), "Expected Refrão label, got " + stanzas.get(1).label);
        System.out.println("[PASS] Test 2: LyricsCleaner anti-chord & stanza splitting");
    }

    private static void testQrSvgGenerator() {
        String url = "http://192.168.15.42:8765/";
        String svg = QrSvgGenerator.generateSvg(url, "#030A24", "#FFFFFF");
        assertTrue(svg.startsWith("<svg ") && svg.endsWith("</svg>"), "Invalid SVG wrapper");
        assertTrue(svg.contains("viewBox=\"0 0 "), "Missing viewBox");

        boolean[][] m = QrSvgGenerator.encode(url);
        int n = m.length;
        assertTrue(n == 25 || n == 29, "Expected V2(25) or V3(29) QR matrix for 26-char URL, got " + n);
        // Check top-left, top-right, bottom-left 7x7 finder corners are dark
        assertTrue(m[0][0] && m[3][3] && m[6][6], "Top-left finder invalid");
        assertTrue(m[0][n - 1] && m[3][n - 4], "Top-right finder invalid");
        assertTrue(m[n - 1][0] && m[n - 4][3], "Bottom-left finder invalid");
        // Check timing pattern alternation at row 6
        assertTrue(m[6][8] && !m[6][9] && m[6][10], "Horizontal timing pattern invalid");
        System.out.println("[PASS] Test 3: QrSvgGenerator ISO matrix & SVG output");
    }

    private static void testMultiPhoneServerSyncAndWebSockets() throws Exception {
        File tmpJson = File.createTempFile("openlyricscast_test_", ".json");
        tmpJson.deleteOnExit();
        tmpJson.delete();

        SongRepository repo = new SongRepository(tmpJson);
        LyricsTvServer server = new LyricsTvServer(
            repo,
            name -> ("<html>" + name + "</html>").getBytes(StandardCharsets.UTF_8),
            0
        );
        server.setAdvertisedIp("127.0.0.1");
        server.start(false);
        int port = server.getPort();

        try (
            TestWsClient tvDisplay = new TestWsClient("127.0.0.1", port, "/ws?role=tv");
            TestWsClient phone1 = new TestWsClient("127.0.0.1", port, "/ws?role=remote");
            TestWsClient phone2 = new TestWsClient("127.0.0.1", port, "/ws?role=remote")
        ) {
            // Drain initial join broadcasts until client count == 2
            Map<String, Object> joined = waitForMessage(phone2, m -> JsonUtil.getInt(m, "clients", -1) == 2, 2000);
            assertTrue(joined != null, "Expected 2 remote clients (excluding tv display)");

            // Phone 1 adds a new song (>126 bytes payload triggers 16-bit WebSocket frame encoding)
            Song newSong = new Song(
                "song-test-sync",
                "Águas Purificadoras",
                "Diante do Trono",
                "letras",
                true,
                System.currentTimeMillis(),
                Arrays.asList(
                    new Stanza("st1", "Verso 1", "Existe um rio, Senhor\nQue flui do Teu grande amor"),
                    new Stanza("st2", "Refrão", "Eu quero beber do Teu rio, Senhor\nSacia a minha sede com Teu amor")
                )
            );
            String postResp = httpJson("POST", "http://127.0.0.1:" + port + "/api/songs", JsonUtil.stringify(newSong.toMap()));
            assertTrue(JsonUtil.getBoolean(JsonUtil.parseObject(postResp), "ok", false), "POST /api/songs failed");

            // Phone 2 and TV receive LIBRARY_UPDATE over WebSocket (>126 bytes frame test)
            Map<String, Object> libMsg = waitForMessage(phone2, m -> "LIBRARY_UPDATE".equals(JsonUtil.getString(m, "type", "")), 2000);
            assertTrue(libMsg != null, "Phone 2 missed LIBRARY_UPDATE broadcast");

            // Phone 3 (fresh HTTP GET /api/state) sees the new song immediately
            String stateRaw = httpJson("GET", "http://127.0.0.1:" + port + "/api/state", null);
            assertTrue(stateRaw.contains("song-test-sync") && stateRaw.contains("Águas Purificadoras"), "Fresh client missing persisted song");

            // Phone 1 sends a masked WebSocket tapStanza command (>126 bytes via padding to test 16-bit masked read!)
            String padding = "x".repeat(130);
            String wsCmd = JsonUtil.stringify(JsonUtil.mapOf(
                "action", "tapStanza",
                "songId", "song-test-sync",
                "index", 1,
                "pad", padding
            ));
            phone1.sendMaskedText(wsCmd);

            Map<String, Object> tvLive = waitForMessage(
                tvDisplay,
                m -> {
                    Map<String, Object> st = JsonUtil.getMap(m, "state");
                    return st != null
                        && "LIVE".equals(JsonUtil.getString(st, "mode", ""))
                        && JsonUtil.getInt(st, "activeStanzaIndex", -1) == 1
                        && "song-test-sync".equals(JsonUtil.getString(st, "activeSongId", ""));
                },
                2000
            );
            assertTrue(tvLive != null, "TV display did not receive LIVE stanza 1 update via WebSocket");

            // Reorder stanzas while stanza st2 (index 1) is LIVE on the TV -> TV stays anchored on st2 (now index 0)
            Song reorderedSong = new Song(
                "song-test-sync",
                "Águas Purificadoras",
                "Diante do Trono",
                "letras",
                true,
                System.currentTimeMillis(),
                Arrays.asList(
                    new Stanza("st2", "Refrão", "Eu quero beber do Teu rio, Senhor\nSacia a minha sede com Teu amor"),
                    new Stanza("st1", "Verso 1", "Existe um rio, Senhor\nQue flui do Teu grande amor")
                )
            );
            String reorderResp = httpJson("POST", "http://127.0.0.1:" + port + "/api/songs", JsonUtil.stringify(reorderedSong.toMap()));
            Map<String, Object> reorderJson = JsonUtil.parseObject(reorderResp);
            assertTrue(JsonUtil.getBoolean(reorderJson, "ok", false), "Reorder POST /api/songs failed");
            Map<String, Object> reorderState = JsonUtil.getMap(reorderJson, "state");
            assertTrue(JsonUtil.getInt(reorderState, "activeStanzaIndex", -1) == 0, "Expected activeStanzaIndex to follow st2 to index 0, got " + reorderState);

            String stateAfterReorder = httpJson("GET", "http://127.0.0.1:" + port + "/api/state", null);
            Map<String, Object> afterMap = JsonUtil.parseObject(stateAfterReorder);
            Map<String, Object> afterState = JsonUtil.getMap(afterMap, "state");
            assertTrue(JsonUtil.getInt(afterState, "activeStanzaIndex", -1) == 0, "Persisted activeStanzaIndex mismatch after reorder");
            Map<String, Object> afterActiveSong = JsonUtil.getMap(afterMap, "activeSong");
            List<Object> afterStanzas = JsonUtil.getList(afterActiveSong, "stanzas");
            assertTrue(afterStanzas != null && afterStanzas.size() == 2, "Expected 2 stanzas after reorder");
            @SuppressWarnings("unchecked")
            Map<String, Object> firstStanza = (Map<String, Object>) afterStanzas.get(0);
            @SuppressWarnings("unchecked")
            Map<String, Object> secondStanza = (Map<String, Object>) afterStanzas.get(1);
            assertTrue("st2".equals(JsonUtil.getString(firstStanza, "id", "")), "Expected st2 at index 0 after reorder");
            assertTrue("st1".equals(JsonUtil.getString(secondStanza, "id", "")), "Expected st1 at index 1 after reorder");

            Map<String, Object> tvReordered = waitForMessage(
                tvDisplay,
                m -> "LIBRARY_UPDATE".equals(JsonUtil.getString(m, "type", ""))
                    && JsonUtil.getInt(JsonUtil.getMap(m, "state"), "activeStanzaIndex", -1) == 0,
                2000
            );
            assertTrue(tvReordered != null, "TV display did not receive reordered activeStanzaIndex via WebSocket");
            System.out.println("[PASS] Test 4: Multi-phone sync, persistence, stanza reorder tracking & 16-bit WebSocket frames");
        } finally {
            server.stop();
        }
    }

    private static void testLowLatencyProjectionPaths() throws Exception {
        File tmpJson = File.createTempFile("openlyricscast_fast_", ".json");
        tmpJson.deleteOnExit();
        tmpJson.delete();

        SongRepository repo = new SongRepository(tmpJson);
        LyricsTvServer server = new LyricsTvServer(
            repo,
            name -> ("<html>" + name + "</html>").getBytes(StandardCharsets.UTF_8),
            0
        );
        server.setAdvertisedIp("127.0.0.1");

        List<String> localEvents = new CopyOnWriteArrayList<>();
        server.setLocalProjectionListener(localEvents::add);
        server.start(true);
        int port = server.getPort();

        try (
            TestWsClient phone = new TestWsClient("127.0.0.1", port, "/ws?role=remote");
            DatagramSocket udp = new DatagramSocket()
        ) {
            udp.setSoTimeout(300);
            InetAddress localhost = InetAddress.getByName("127.0.0.1");
            boolean udpReady = false;
            byte[] discoverBytes = "OLC_DISCOVER".getBytes(StandardCharsets.UTF_8);
            byte[] rxBuf = new byte[512];
            for (int attempt = 0; attempt < 10 && !udpReady; attempt++) {
                try {
                    udp.send(new DatagramPacket(discoverBytes, discoverBytes.length, localhost, LyricsTvServer.DISCOVERY_UDP_PORT));
                    DatagramPacket rx = new DatagramPacket(rxBuf, rxBuf.length);
                    udp.receive(rx);
                    String reply = new String(rx.getData(), 0, rx.getLength(), StandardCharsets.UTF_8);
                    if (reply.startsWith("OLC_TV|")) {
                        udpReady = true;
                    }
                } catch (Exception ignored) {
                    Thread.sleep(50);
                }
            }
            assertTrue(udpReady, "UDP discovery listener did not respond on port " + LyricsTvServer.DISCOVERY_UDP_PORT);

            // Drain initial CLIENT_JOINED
            Map<String, Object> joined = waitForMessage(phone, m -> "CLIENT_JOINED".equals(JsonUtil.getString(m, "type", "")), 2000);
            assertTrue(joined != null, "Expected CLIENT_JOINED message");
            int countBeforeTap = localEvents.size();

            // 1. Select song via WebSocket with cmdId -> LocalProjectionListener fires immediately with activeSong
            phone.sendMaskedText(JsonUtil.stringify(JsonUtil.mapOf(
                "action", "tapStanza",
                "songId", "seed-porque-ele-vive",
                "index", 0,
                "cmdId", "cmd-dup-1"
            )));
            Map<String, Object> wsUpdate0 = waitForMessage(
                phone,
                m -> "STATE_UPDATE".equals(JsonUtil.getString(m, "type", ""))
                    && JsonUtil.getInt(JsonUtil.getMap(m, "state"), "activeStanzaIndex", -1) == 0,
                2000
            );
            assertTrue(wsUpdate0 != null, "Expected STATE_UPDATE for stanza 0");
            assertTrue(wsUpdate0.containsKey("activeSong"), "Song change update should include activeSong");
            assertTrue(localEvents.size() == countBeforeTap + 1, "LocalProjectionListener should fire once");
            Map<String, Object> local0 = JsonUtil.parseObject(localEvents.get(localEvents.size() - 1));
            assertTrue("seed-porque-ele-vive".equals(JsonUtil.getString(JsonUtil.getMap(local0, "state"), "activeSongId", "")), "Local listener activeSongId mismatch");

            // 2. Duplicate cmdId must be ignored (step must NOT advance index to 1)
            phone.sendMaskedText(JsonUtil.stringify(JsonUtil.mapOf(
                "action", "step",
                "delta", 1,
                "cmdId", "cmd-dup-1"
            )));
            Thread.sleep(80);
            assertTrue(localEvents.size() == countBeforeTap + 1, "Duplicate cmdId should not trigger second local event");

            // 3. Fast-path UDP OLC_CMD| command updates stanza 1 directly with minimal fast payload (no songs, no qrSvg)
            String udpCmdJson = JsonUtil.stringify(JsonUtil.mapOf(
                "action", "tapStanza",
                "songId", "seed-porque-ele-vive",
                "index", 1,
                "cmdId", "cmd-udp-2"
            ));
            byte[] udpPayload = ("OLC_CMD|" + udpCmdJson).getBytes(StandardCharsets.UTF_8);
            udp.send(new DatagramPacket(udpPayload, udpPayload.length, localhost, LyricsTvServer.DISCOVERY_UDP_PORT));

            Map<String, Object> wsUpdate1 = waitForMessage(
                phone,
                m -> "STATE_UPDATE".equals(JsonUtil.getString(m, "type", ""))
                    && JsonUtil.getInt(JsonUtil.getMap(m, "state"), "activeStanzaIndex", -1) == 1,
                2000
            );
            assertTrue(wsUpdate1 != null, "UDP OLC_CMD did not broadcast stanza 1 update to WS client");
            assertTrue(!wsUpdate1.containsKey("songs") && !wsUpdate1.containsKey("qrSvg"), "Fast delta payload should omit songs and qrSvg");
            assertTrue(localEvents.size() == countBeforeTap + 2, "LocalProjectionListener should receive UDP fast update");

            // 4. Dual-path arrival: same cmdId arriving over WS after UDP must be deduplicated
            phone.sendMaskedText(JsonUtil.stringify(JsonUtil.mapOf(
                "action", "step",
                "delta", 1,
                "cmdId", "cmd-udp-2"
            )));
            Thread.sleep(80);
            assertTrue(localEvents.size() == countBeforeTap + 2, "WS duplicate of UDP cmdId should be ignored");

            System.out.println("[PASS] Test 5: LocalProjectionListener, fast delta payloads, cmdId dedup & UDP OLC_CMD");
        } finally {
            server.stop();
        }
    }

    private static void testOnlineLyricsSearchAndFetch() throws Exception {
        // 1. Worship search by title + artist with Portuguese accents
        List<Map<String, Object>> worshipResults = LetrasSearchClient.search("Bondade de Deus Isaias Saad");
        assertTrue(!worshipResults.isEmpty(), "Online search returned no results for Bondade de Deus");
        Map<String, Object> topWorship = worshipResults.get(0);
        assertTrue(
            JsonUtil.getString(topWorship, "title", "").toLowerCase(Locale.ROOT).contains("bondade de deus"),
            "Expected Bondade de Deus at #1, got: " + topWorship
        );
        Song fetchedWorship = LetrasSearchClient.fetchLyrics(
            JsonUtil.getString(topWorship, "provider", ""),
            JsonUtil.getString(topWorship, "dns", ""),
            JsonUtil.getString(topWorship, "slug", ""),
            JsonUtil.getString(topWorship, "title", ""),
            JsonUtil.getString(topWorship, "artist", ""),
            JsonUtil.getString(topWorship, "plainLyrics", "")
        );
        assertTrue(fetchedWorship.stanzas.size() >= 3, "Expected >= 3 stanzas, got " + fetchedWorship.stanzas.size());
        StringBuilder fullWorship = new StringBuilder();
        for (Stanza s : fetchedWorship.stanzas) fullWorship.append(s.text).append('\n');
        assertTrue(fullWorship.toString().toLowerCase(Locale.ROOT).contains("bondade de deus"), "Fetched lyrics did not match song");

        // 2. Lyric snippet search WITH punctuation ("?" / "!") must rank the matching song #1
        List<Map<String, Object>> evanescenceResults = LetrasSearchClient.search("How can you see into my eyes like open doors?");
        assertTrue(!evanescenceResults.isEmpty(), "Snippet search returned no results");
        Map<String, Object> topSnippet = evanescenceResults.get(0);
        String topTitle = JsonUtil.getString(topSnippet, "title", "");
        String topArtist = JsonUtil.getString(topSnippet, "artist", "");
        assertTrue(
            topTitle.toLowerCase(Locale.ROOT).contains("bring me to life") && topArtist.toLowerCase(Locale.ROOT).contains("evanescence"),
            "Expected Bring Me To Life - Evanescence at #1, got: " + topTitle + " - " + topArtist
        );
        Song fetchedSnippet = LetrasSearchClient.fetchLyrics(
            JsonUtil.getString(topSnippet, "provider", ""),
            JsonUtil.getString(topSnippet, "dns", ""),
            JsonUtil.getString(topSnippet, "slug", ""),
            topTitle,
            topArtist,
            JsonUtil.getString(topSnippet, "plainLyrics", "")
        );
        StringBuilder fullSnippet = new StringBuilder();
        for (Stanza s : fetchedSnippet.stanzas) fullSnippet.append(s.text).append('\n');
        String lowSnippet = fullSnippet.toString().toLowerCase(Locale.ROOT);
        assertTrue(lowSnippet.contains("open doors") && lowSnippet.contains("wake me up"), "Fetched Evanescence lyrics missing expected lines");

        // 3. Portuguese lyric snippet search WITH punctuation
        List<Map<String, Object>> ptSnippetResults = LetrasSearchClient.search("Te amo, Deus, tua graça nunca falha!");
        assertTrue(!ptSnippetResults.isEmpty(), "PT snippet search returned no results");
        assertTrue(
            JsonUtil.getString(ptSnippetResults.get(0), "title", "").toLowerCase(Locale.ROOT).contains("bondade de deus"),
            "Expected Bondade de Deus at #1 for PT snippet, got: " + ptSnippetResults.get(0)
        );

        System.out.println("[PASS] Test 6: Live online title & lyric-snippet search (" + fetchedWorship.source + " + " + fetchedSnippet.source + ")");
    }

    private static void testGeminiOcrClientAndServerEndpoint() throws Exception {
        // 1. Empty API key throws descriptive message
        boolean threwEmptyKey = false;
        try {
            GeminiOcrClient.extractFromSheetImage("AA==", "image/jpeg", "   ");
        } catch (IOException ex) {
            threwEmptyKey = ex.getMessage().contains("Configure sua chave");
        }
        assertTrue(threwEmptyKey, "Expected empty API key IOException");

        // 2. Request payload uses thinking_level=low and valid Interactions schema
        Map<String, Object> reqPayload = GeminiOcrClient.buildRequestPayload("AA==", "image/jpeg");
        assertTrue("gemini-3.8-flash".equals(reqPayload.get("model")), "Unexpected model: " + reqPayload.get("model"));
        assertTrue(Boolean.FALSE.equals(reqPayload.get("store")), "Expected store=false");
        Map<String, Object> genCfg = JsonUtil.getMap(reqPayload, "generation_config");
        assertTrue(genCfg != null && "low".equals(JsonUtil.getString(genCfg, "thinking_level", "")), "Expected thinking_level=low");
        Map<String, Object> respFmt = JsonUtil.getMap(reqPayload, "response_format");
        assertTrue(
            respFmt != null
                && "text".equals(JsonUtil.getString(respFmt, "type", ""))
                && "application/json".equals(JsonUtil.getString(respFmt, "mime_type", "")),
            "Unexpected response_format"
        );
        List<Object> inputList = JsonUtil.getList(reqPayload, "input");
        assertTrue(inputList != null && inputList.size() == 2, "Expected text + image input parts");

        // 3. Error extraction handles both object and array-wrapped API errors
        assertTrue(
            "Chave inválida".equals(GeminiOcrClient.extractErrorMessage("{\"error\":{\"message\":\"Chave inválida\"}}")),
            "Object error extraction failed"
        );
        assertTrue(
            "Permission denied".equals(GeminiOcrClient.extractErrorMessage("[{\"error\":{\"code\":403,\"message\":\"Permission denied\"}}]")),
            "Array error extraction failed"
        );

        // 4. Local stub returns realistic Interactions steps response with thought + model_output
        String innerSongJson = JsonUtil.stringify(JsonUtil.mapOf(
            "title", "Bondade de Deus",
            "artist", "Isaías Saad",
            "stanzas", Arrays.asList(
                JsonUtil.mapOf("label", "Verso 1", "text", "G   D/F#\nTe amo, Deus\nTua graça nunca falha"),
                JsonUtil.mapOf("label", "Refrão", "text", "Eu cantarei da bondade de Deus")
            )
        ));
        String geminiOkResp = JsonUtil.stringify(JsonUtil.mapOf(
            "id", "int_test_1",
            "status", "completed",
            "steps", Arrays.asList(
                JsonUtil.mapOf("type", "thought", "signature", "sig123"),
                JsonUtil.mapOf(
                    "type", "model_output",
                    "content", Arrays.asList(JsonUtil.mapOf("type", "text", "text", innerSongJson))
                )
            )
        ));
        try (ServerSocket stub = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> serveSingleStubResponse(stub, 200, "OK", geminiOkResp));
            t.start();
            Song ocrSong = GeminiOcrClient.extractFromSheetImage(
                "AA==",
                "image/jpeg",
                "fake-key",
                "http://127.0.0.1:" + stub.getLocalPort() + "/v1beta/interactions"
            );
            t.join(2000);
            assertTrue("Bondade de Deus".equals(ocrSong.title), "OCR title mismatch: " + ocrSong.title);
            assertTrue("Isaías Saad".equals(ocrSong.artist), "OCR artist mismatch: " + ocrSong.artist);
            assertTrue("camera_ai".equals(ocrSong.source), "OCR source mismatch");
            assertTrue(ocrSong.stanzas.size() == 2, "Expected 2 OCR stanzas, got " + ocrSong.stanzas.size());
            String v1 = ocrSong.stanzas.get(0).text;
            assertTrue(!v1.contains("D/F#") && v1.contains("Te amo, Deus"), "Chord leaked or lyric lost: " + v1);
        }

        // 5. HTTP 403 array-wrapped error response throws clean IOException
        String gemini403Resp = "[{\"error\":{\"code\":403,\"message\":\"Permission denied on service\"}}]";
        try (ServerSocket stub = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> serveSingleStubResponse(stub, 403, "Forbidden", gemini403Resp));
            t.start();
            boolean threw403 = false;
            try {
                GeminiOcrClient.extractFromSheetImage(
                    "AA==",
                    "image/jpeg",
                    "fake-key",
                    "http://127.0.0.1:" + stub.getLocalPort() + "/v1beta/interactions"
                );
            } catch (IOException ex) {
                threw403 = ex.getMessage().contains("403") && ex.getMessage().contains("Permission denied on service");
            }
            t.join(2000);
            assertTrue(threw403, "Expected clean 403 error message");
        }

        // 6. LyricsTvServer POST /api/ocr with empty apiKey returns HTTP 400 JSON promptly
        File tmpJson = File.createTempFile("openlyricscast_ocr_", ".json");
        tmpJson.deleteOnExit();
        tmpJson.delete();
        SongRepository repo = new SongRepository(tmpJson);
        LyricsTvServer server = new LyricsTvServer(repo, name -> new byte[0], 0);
        server.start(false);
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL("http://127.0.0.1:" + server.getPort() + "/api/ocr").openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(3000);
            conn.setReadTimeout(3000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write("{\"imageBase64\":\"AA==\",\"mimeType\":\"image/jpeg\",\"apiKey\":\"\"}".getBytes(StandardCharsets.UTF_8));
            }
            int code = conn.getResponseCode();
            assertTrue(code == 400, "Expected HTTP 400 for empty apiKey on /api/ocr, got " + code);
            String errBody;
            try (InputStream is = conn.getErrorStream()) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while (is != null && (n = is.read(buf)) != -1) baos.write(buf, 0, n);
                errBody = baos.toString(StandardCharsets.UTF_8.name());
            } finally {
                conn.disconnect();
            }
            Map<String, Object> errJson = JsonUtil.parseObject(errBody);
            assertTrue(!JsonUtil.getBoolean(errJson, "ok", true), "Expected ok=false from /api/ocr");
            assertTrue(JsonUtil.getString(errJson, "error", "").contains("chave"), "Expected missing key message from /api/ocr");

            // 7. OPTIONS /api/songs returns HTTP 204 with CORS + Private Network Access headers
            HttpURLConnection optConn = (HttpURLConnection) new URL("http://127.0.0.1:" + server.getPort() + "/api/songs").openConnection();
            optConn.setRequestMethod("OPTIONS");
            optConn.setConnectTimeout(3000);
            optConn.setReadTimeout(3000);
            try {
                int optCode = optConn.getResponseCode();
                assertTrue(optCode == 204, "Expected HTTP 204 for OPTIONS /api/songs, got " + optCode);
                assertTrue("*".equals(optConn.getHeaderField("Access-Control-Allow-Origin")), "Missing Access-Control-Allow-Origin: *");
                assertTrue("true".equalsIgnoreCase(optConn.getHeaderField("Access-Control-Allow-Private-Network")), "Missing Access-Control-Allow-Private-Network: true");
            } finally {
                optConn.disconnect();
            }
        } finally {
            server.stop();
        }

        System.out.println("[PASS] Test 7: GeminiOcrClient payload, stubbed steps parse, 403 array errors & /api/ocr HTTP 400");
    }

    private static void serveSingleStubResponse(ServerSocket srv, int statusCode, String statusText, String jsonBody) {
        try (Socket sock = srv.accept()) {
            sock.setSoTimeout(3000);
            InputStream in = sock.getInputStream();
            ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
            int state = 0;
            int b;
            while ((b = in.read()) != -1) {
                hdrBuf.write(b);
                if (state == 0 && b == '\r') state = 1;
                else if (state == 1 && b == '\n') state = 2;
                else if (state == 2 && b == '\r') state = 3;
                else if (state == 3 && b == '\n') break;
                else state = (b == '\r') ? 1 : 0;
            }
            String headers = hdrBuf.toString(StandardCharsets.ISO_8859_1.name());
            int contentLength = 0;
            for (String line : headers.split("\r\n")) {
                int idx = line.indexOf(':');
                if (idx > 0 && "content-length".equalsIgnoreCase(line.substring(0, idx).trim())) {
                    contentLength = Integer.parseInt(line.substring(idx + 1).trim());
                }
            }
            byte[] drain = new byte[4096];
            int remaining = contentLength;
            while (remaining > 0) {
                int n = in.read(drain, 0, Math.min(drain.length, remaining));
                if (n == -1) break;
                remaining -= n;
            }
            byte[] respBytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            String respHdr = "HTTP/1.1 " + statusCode + " " + statusText + "\r\n"
                + "Content-Type: application/json; charset=utf-8\r\n"
                + "Content-Length: " + respBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
            OutputStream out = sock.getOutputStream();
            out.write(respHdr.getBytes(StandardCharsets.US_ASCII));
            out.write(respBytes);
            out.flush();
        } catch (Exception ignored) {}
    }

    private interface MsgPred {
        boolean test(Map<String, Object> m);
    }

    private static Map<String, Object> waitForMessage(TestWsClient client, MsgPred pred, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String txt = client.readText((int) Math.max(100, deadline - System.currentTimeMillis()));
            if (txt == null) break;
            Map<String, Object> m = JsonUtil.parseObject(txt);
            if (pred.test(m)) return m;
        }
        return null;
    }

    private static String httpJson(String method, String urlStr, String jsonBody) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setRequestMethod(method);
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        if (jsonBody != null) {
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream os = conn.getOutputStream()) {
                os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
            }
        }
        try (InputStream is = conn.getInputStream()) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
            return baos.toString(StandardCharsets.UTF_8.name());
        } finally {
            conn.disconnect();
        }
    }

    private static final class TestWsClient implements AutoCloseable {
        private final Socket sock;
        private final InputStream in;
        private final OutputStream out;
        private final SecureRandom rng = new SecureRandom();

        TestWsClient(String host, int port, String path) throws Exception {
            this.sock = new Socket(host, port);
            this.in = sock.getInputStream();
            this.out = sock.getOutputStream();

            byte[] keyBytes = new byte[16];
            rng.nextBytes(keyBytes);
            String key = Base64.getEncoder().encodeToString(keyBytes);
            String req = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + ":" + port + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
            out.write(req.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            StringBuilder hdr = new StringBuilder();
            int b;
            while ((b = in.read()) != -1) {
                hdr.append((char) b);
                if (hdr.toString().endsWith("\r\n\r\n")) break;
            }
            if (!hdr.toString().contains("101")) {
                throw new IOException("WS handshake failed: " + hdr);
            }
        }

        void sendMaskedText(String msg) throws IOException {
            byte[] payload = msg.getBytes(StandardCharsets.UTF_8);
            byte[] mask = new byte[4];
            rng.nextBytes(mask);
            ByteArrayOutputStream frame = new ByteArrayOutputStream();
            frame.write(0x81);
            if (payload.length <= 125) {
                frame.write(0x80 | payload.length);
            } else {
                frame.write(0x80 | 126);
                frame.write((payload.length >>> 8) & 0xFF);
                frame.write(payload.length & 0xFF);
            }
            frame.write(mask);
            for (int i = 0; i < payload.length; i++) {
                frame.write(payload[i] ^ mask[i & 3]);
            }
            out.write(frame.toByteArray());
            out.flush();
        }

        String readText(int timeoutMs) throws IOException {
            sock.setSoTimeout(timeoutMs);
            int b1 = in.read();
            if (b1 == -1) return null;
            int b2 = in.read();
            if (b2 == -1) return null;
            int len = b2 & 0x7F;
            if (len == 126) {
                byte[] ext = readExact(2);
                len = ((ext[0] & 0xFF) << 8) | (ext[1] & 0xFF);
            } else if (len == 127) {
                byte[] ext = readExact(8);
                len = 0;
                for (int i = 0; i < 8; i++) len = (len << 8) | (ext[i] & 0xFF);
            }
            byte[] data = readExact(len);
            return new String(data, StandardCharsets.UTF_8);
        }

        private byte[] readExact(int len) throws IOException {
            byte[] buf = new byte[len];
            int off = 0;
            while (off < len) {
                int n = in.read(buf, off, len - off);
                if (n == -1) throw new EOFException();
                off += n;
            }
            return buf;
        }

        @Override
        public void close() throws IOException {
            sock.close();
        }
    }
}

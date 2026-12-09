package com.openlyricscast.mobile;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import com.openlyricscast.core.LyricsTvServer;
import com.openlyricscast.core.JsonUtil;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Multi-method local Wi-Fi discovery combining NsdManager (_openlyricscast._tcp.),
 * UDP broadcast (8766), and fast 32-thread /24 HTTP /api/ping probing.
 */
public final class LanDiscovery {

    private LanDiscovery() {}

    public static List<Map<String, Object>> discover(Context context) {
        Map<String, Map<String, Object>> found = new ConcurrentHashMap<>();
        String selfIp = detectOwnLanIpv4();

        WifiManager.MulticastLock mLock = null;
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                mLock = wm.createMulticastLock("OpenLyricsCast:Discovery");
                mLock.setReferenceCounted(false);
                mLock.acquire();
            }
        } catch (Exception ignored) {}

        // 1. NsdManager service discovery in parallel
        NsdManager nsd = null;
        NsdManager.DiscoveryListener listener = null;
        try {
            nsd = (NsdManager) context.getSystemService(Context.NSD_SERVICE);
            if (nsd != null) {
                final NsdManager nsdRef = nsd;
                listener = new NsdManager.DiscoveryListener() {
                    @Override public void onDiscoveryStarted(String regType) {}
                    @Override public void onServiceFound(NsdServiceInfo serviceInfo) {
                        if (serviceInfo.getServiceType() != null && serviceInfo.getServiceType().contains("_openlyricscast")) {
                            try {
                                nsdRef.resolveService(serviceInfo, new NsdManager.ResolveListener() {
                                    @Override public void onResolveFailed(NsdServiceInfo si, int err) {}
                                    @Override public void onServiceResolved(NsdServiceInfo si) {
                                        InetAddress host = si.getHost();
                                        if (host != null && host.getHostAddress() != null) {
                                            probeAndRecord(host.getHostAddress(), si.getPort(), found);
                                        }
                                    }
                                });
                            } catch (Exception ignored) {}
                        }
                    }
                    @Override public void onServiceLost(NsdServiceInfo serviceInfo) {}
                    @Override public void onDiscoveryStopped(String serviceType) {}
                    @Override public void onStartDiscoveryFailed(String serviceType, int errorCode) {}
                    @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
                };
                nsd.discoverServices("_openlyricscast._tcp.", NsdManager.PROTOCOL_DNS_SD, listener);
            }
        } catch (Exception ignored) {}

        // 2. UDP Broadcast probe (8766)
        Thread udpThread = new Thread(() -> probeUdpBroadcast(selfIp, found), "OpenLyricsDiscovery-UDP");
        udpThread.start();

        // 3. Fast 32-thread /24 HTTP /api/ping sweep (finishes in ~500-700ms)
        if (selfIp != null) {
            int dot = selfIp.lastIndexOf('.');
            if (dot > 0) {
                String prefix = selfIp.substring(0, dot + 1);
                ExecutorService pool = Executors.newFixedThreadPool(32);
                CountDownLatch latch = new CountDownLatch(254);
                for (int host = 1; host <= 254; host++) {
                    final String candidate = prefix + host;
                    pool.submit(() -> {
                        try {
                            probeAndRecord(candidate, LyricsTvServer.DEFAULT_PORT, found);
                        } finally {
                            latch.countDown();
                        }
                    });
                }
                try { latch.await(1300, TimeUnit.MILLISECONDS); } catch (InterruptedException ignored) {}
                pool.shutdownNow();
            }
        }

        try { udpThread.join(450); } catch (InterruptedException ignored) {}

        if (nsd != null && listener != null) {
            try { nsd.stopServiceDiscovery(listener); } catch (Exception ignored) {}
        }
        if (mLock != null && mLock.isHeld()) {
            try { mLock.release(); } catch (Exception ignored) {}
        }

        return new ArrayList<>(found.values());
    }

    private static void probeUdpBroadcast(String selfIp, Map<String, Map<String, Object>> found) {
        try (DatagramSocket sock = new DatagramSocket()) {
            sock.setBroadcast(true);
            sock.setSoTimeout(450);
            byte[] req = "OLC_DISCOVER".getBytes(StandardCharsets.UTF_8);

            try {
                sock.send(new DatagramPacket(req, req.length, InetAddress.getByName("255.255.255.255"), LyricsTvServer.DISCOVERY_UDP_PORT));
            } catch (Exception ignored) {}

            if (selfIp != null && selfIp.lastIndexOf('.') > 0) {
                String bcast = selfIp.substring(0, selfIp.lastIndexOf('.') + 1) + "255";
                try {
                    sock.send(new DatagramPacket(req, req.length, InetAddress.getByName(bcast), LyricsTvServer.DISCOVERY_UDP_PORT));
                } catch (Exception ignored) {}
            }

            long deadline = System.currentTimeMillis() + 650;
            byte[] buf = new byte[512];
            while (System.currentTimeMillis() < deadline) {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                sock.receive(pkt);
                String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8).trim();
                if (msg.startsWith("OLC_TV|")) {
                    String[] parts = msg.split("\\|");
                    String ip = parts.length > 1 && !parts[1].isEmpty() ? parts[1] : pkt.getAddress().getHostAddress();
                    int port = LyricsTvServer.DEFAULT_PORT;
                    if (parts.length > 2) {
                        try { port = Integer.parseInt(parts[2]); } catch (NumberFormatException ignored) {}
                    }
                    probeAndRecord(ip, port, found);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static void probeAndRecord(String ip, int port, Map<String, Map<String, Object>> found) {
        String key = ip + ":" + port;
        if (found.containsKey(key)) return;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL("http://" + ip + ":" + port + "/api/ping").openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(220);
            conn.setReadTimeout(260);
            if (conn.getResponseCode() != 200) return;

            String body;
            try (InputStream is = conn.getInputStream()) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[1024];
                int n;
                while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
                body = baos.toString(StandardCharsets.UTF_8.name());
            }
            Map<String, Object> ping = JsonUtil.parseObject(body);
            if (!JsonUtil.getBoolean(ping, "ok", false)) return;
            if (!"OpenLyrics Cast".equals(JsonUtil.getString(ping, "app", ""))) return;

            Map<String, Object> item = new LinkedHashMap<>();
            item.put("ip", ip);
            item.put("port", port);
            item.put("groupName", JsonUtil.getString(ping, "groupName", "OpenLyrics Cast TV"));
            item.put("clients", JsonUtil.getInt(ping, "clients", 0));
            found.put(key, item);
        } catch (Exception ignored) {
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String detectOwnLanIpv4() {
        String fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                String name = nif.getName() == null ? "" : nif.getName().toLowerCase();
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    if (name.startsWith("wlan")) return ip;
                    if (fallback == null && (ip.startsWith("192.168.") || ip.startsWith("10."))) {
                        fallback = ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return fallback;
    }
}

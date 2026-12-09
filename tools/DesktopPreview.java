import com.openlyricscast.core.LyricsTvServer;
import com.openlyricscast.core.SongRepository;
import java.io.File;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.util.Enumeration;

/**
 * Local desktop preview server running LyricsTvServer on port 8765 for instant testing on PC + Wi-Fi phones.
 */
public final class DesktopPreview {

    public static void main(String[] args) throws Exception {
        File root = new File(args.length > 0 ? args[0] : ".");
        File webDir = new File(root, "web-ui");
        File dbFile = new File(root, "preview-data/songs_db.json");

        SongRepository repo = new SongRepository(dbFile);
        LyricsTvServer server = new LyricsTvServer(
            repo,
            name -> Files.readAllBytes(new File(webDir, name).toPath()),
            LyricsTvServer.DEFAULT_PORT
        );

        String lanIp = detectLanIpv4();
        server.setAdvertisedIp(lanIp);
        server.start(true);

        System.out.println("====================================================");
        System.out.println(" OpenLyrics Cast Preview rodando!");
        System.out.println(" TV Screen  : http://127.0.0.1:" + server.getPort() + "/tv");
        System.out.println(" Remote PC  : http://127.0.0.1:" + server.getPort() + "/remote");
        System.out.println(" Wi-Fi Phone: http://" + lanIp + ":" + server.getPort() + "/");
        System.out.println(" Pressione Ctrl+C para encerrar.");
        System.out.println("====================================================");

        Thread.currentThread().join();
    }

    private static String detectLanIpv4() {
        String best = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface nif = ifaces.nextElement();
                if (!nif.isUp() || nif.isLoopback() || nif.isVirtual()) continue;
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip != null && ip.startsWith("192.168.")) return ip;
                    if (best == null && ip != null && (ip.startsWith("10.") || ip.startsWith("172."))) best = ip;
                }
            }
        } catch (Exception ignored) {}
        return best != null ? best : "127.0.0.1";
    }
}

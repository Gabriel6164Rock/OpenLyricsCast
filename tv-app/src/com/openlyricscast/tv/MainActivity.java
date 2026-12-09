package com.openlyricscast.tv;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.openlyricscast.core.LyricsTvServer;
import com.openlyricscast.core.Models.ProjectionState;
import com.openlyricscast.core.SongRepository;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * Android TV / TV Box host activity: runs the embedded LyricsTvServer, registers mDNS discovery,
 * keeps screen & Wi-Fi awake, and renders the full-screen projection WebView with D-pad navigation.
 */
public class MainActivity extends Activity {

    private WebView webView;
    private LyricsTvServer tvServer;
    private WifiManager.WifiLock wifiLock;
    private WifiManager.MulticastLock multicastLock;
    private NsdManager nsdManager;
    private NsdManager.RegistrationListener nsdListener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ipRefreshTask = new Runnable() {
        @Override
        public void run() {
            refreshLanIp();
            handler.postDelayed(this, 8000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveFullscreen();

        acquireNetworkLocks();
        startTvServer();
        registerNsdService();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#030A24"));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request != null ? request.getUrl() : null;
                String url = uri != null ? uri.toString() : "";
                return !url.startsWith("http://127.0.0.1:");
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return url == null || !url.startsWith("http://127.0.0.1:");
            }
        });
        setContentView(webView);

        webView.loadUrl("http://127.0.0.1:" + tvServer.getPort() + "/tv");
        handler.postDelayed(ipRefreshTask, 4000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyImmersiveFullscreen();
        refreshLanIp();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ipRefreshTask);
        unregisterNsdService();
        if (tvServer != null) {
            tvServer.stop();
        }
        releaseNetworkLocks();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            String jsKey = null;
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                case KeyEvent.KEYCODE_MEDIA_NEXT:
                    jsKey = "RIGHT";
                    break;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                    jsKey = "LEFT";
                    break;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_SPACE:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    jsKey = "ENTER";
                    break;
                case KeyEvent.KEYCODE_BACK:
                case KeyEvent.KEYCODE_ESCAPE:
                    if (tvServer != null && !ProjectionState.MODE_IDLE.equals(tvServer.getMode())) {
                        jsKey = "BACK";
                    }
                    break;
                default:
                    break;
            }
            if (jsKey != null && webView != null) {
                final String keyParam = jsKey;
                webView.evaluateJavascript("window.handleTvKey && window.handleTvKey('" + keyParam + "')", null);
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void startTvServer() {
        File storage = new File(getFilesDir(), "songs_db.json");
        SongRepository repo = new SongRepository(storage);
        tvServer = new LyricsTvServer(repo, this::loadAssetBytes, LyricsTvServer.DEFAULT_PORT);
        tvServer.setAdvertisedIp(detectLanIpv4());
        try {
            tvServer.start(true);
        } catch (IOException e) {
            // Fallback to ephemeral port only if 8765 is unexpectedly occupied
            tvServer = new LyricsTvServer(repo, this::loadAssetBytes, 0);
            tvServer.setAdvertisedIp(detectLanIpv4());
            try {
                tvServer.start(true);
            } catch (IOException ignored) {}
        }
        tvServer.setLocalProjectionListener(json -> {
            final String safeJson = json.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
            runOnUiThread(() -> {
                if (webView != null) {
                    webView.evaluateJavascript("window.applyServerPayload && window.applyServerPayload(" + safeJson + ")", null);
                }
            });
        });
    }

    private void refreshLanIp() {
        if (tvServer == null) return;
        String latest = detectLanIpv4();
        if (!latest.equals(tvServer.getAdvertisedIp())) {
            tvServer.setAdvertisedIp(latest);
            tvServer.broadcastState("IP_UPDATED");
        }
    }

    private byte[] loadAssetBytes(String assetName) throws IOException {
        try (InputStream is = getAssets().open(assetName)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                baos.write(buf, 0, n);
            }
            return baos.toByteArray();
        }
    }

    private void acquireNetworkLocks() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                int lockMode = Build.VERSION.SDK_INT >= 29 ? 4 : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                try {
                    wifiLock = wm.createWifiLock(lockMode, "OpenLyricsCast:WifiLock");
                } catch (Exception ignored) {
                    wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OpenLyricsCast:WifiLock");
                }
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();

                multicastLock = wm.createMulticastLock("OpenLyricsCast:Multicast");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {}
    }

    private void releaseNetworkLocks() {
        try { if (wifiLock != null && wifiLock.isHeld()) wifiLock.release(); } catch (Exception ignored) {}
        try { if (multicastLock != null && multicastLock.isHeld()) multicastLock.release(); } catch (Exception ignored) {}
    }

    private void registerNsdService() {
        try {
            nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
            if (nsdManager == null || tvServer == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("OpenLyrics Cast TV");
            info.setServiceType("_openlyricscast._tcp.");
            info.setPort(tvServer.getPort());
            nsdListener = new NsdManager.RegistrationListener() {
                @Override public void onServiceRegistered(NsdServiceInfo s) {}
                @Override public void onRegistrationFailed(NsdServiceInfo s, int err) {}
                @Override public void onServiceUnregistered(NsdServiceInfo s) {}
                @Override public void onUnregistrationFailed(NsdServiceInfo s, int err) {}
            };
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, nsdListener);
        } catch (Exception ignored) {}
    }

    private void unregisterNsdService() {
        try {
            if (nsdManager != null && nsdListener != null) {
                nsdManager.unregisterService(nsdListener);
            }
        } catch (Exception ignored) {}
    }

    private void applyImmersiveFullscreen() {
        getWindow().getDecorView().setSystemUiVisibility(
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        );
    }

    private static String detectLanIpv4() {
        String best = null;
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
                    if (ip.startsWith("192.168.") && (name.startsWith("wlan") || name.startsWith("eth"))) {
                        return ip;
                    }
                    if (best == null || ip.startsWith("192.168.") || ip.startsWith("10.")) {
                        best = ip;
                    }
                }
            }
        } catch (Exception ignored) {}
        return best != null ? best : "127.0.0.1";
    }
}

package com.openlyricscast.mobile;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import com.openlyricscast.core.GeminiOcrClient;
import com.openlyricscast.core.LyricsTvServer;
import com.openlyricscast.core.JsonUtil;
import com.openlyricscast.core.LetrasSearchClient;
import com.openlyricscast.core.LyricsCleaner;
import com.openlyricscast.core.Models.Song;
import com.openlyricscast.core.Models.Stanza;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Android Mobile controller activity: keeps phone screen awake during live worship,
 * bridges Wi-Fi LAN discovery, native online lyrics fetch, and Camera + Gemini 3.8 Flash OCR.
 */
public class MainActivity extends Activity {

    private static final int REQ_CAMERA_PERM = 1001;
    private static final int REQ_CAMERA_CAPTURE = 1002;
    private static final int REQ_GALLERY_PICK = 1003;
    private static final String PREFS_NAME = "openlyricscast_mobile_prefs";

    private WebView webView;
    private SharedPreferences prefs;
    private WifiManager.WifiLock wifiLock;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final ExecutorService fastUdpExecutor = Executors.newSingleThreadExecutor();
    private DatagramSocket fastUdpSocket;
    private String cachedUdpHost = "";
    private InetAddress cachedUdpAddr;
    private volatile String pendingOcrApiKey = "";
    private boolean webPageLoaded = false;
    private final List<String> pendingJsCalls = new ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(Color.parseColor("#030A24"));
        getWindow().setNavigationBarColor(Color.parseColor("#02081D"));
        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        acquireWifiLock();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#030A24"));
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = (request != null && request.getUrl() != null) ? request.getUrl().toString() : "";
                return !url.startsWith("file:///android_asset/");
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return url == null || !url.startsWith("file:///android_asset/");
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                webPageLoaded = true;
                flushPendingJs();
            }
        });
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new OpenLyricsBridge(), "OpenLyricsBridge");
        setContentView(webView);

        webPageLoaded = false;
        webView.loadUrl("file:///android_asset/remote.html");
    }

    @Override
    protected void onResume() {
        super.onResume();
        acquireWifiLock();
    }

    @Override
    protected void onDestroy() {
        releaseWifiLock();
        fastUdpExecutor.shutdownNow();
        if (fastUdpSocket != null) {
            try { fastUdpSocket.close(); } catch (Exception ignored) {}
        }
        executor.shutdownNow();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private void acquireWifiLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                if (wifiLock == null) {
                    int lockMode = Build.VERSION.SDK_INT >= 29 ? 4 : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                    try {
                        wifiLock = wm.createWifiLock(lockMode, "OpenLyricsCast:MobileWifiLock");
                    } catch (Exception ignored) {
                        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "OpenLyricsCast:MobileWifiLock");
                    }
                    wifiLock.setReferenceCounted(false);
                }
                if (!wifiLock.isHeld()) {
                    wifiLock.acquire();
                }
            }
        } catch (Exception ignored) {}
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == REQ_CAMERA_PERM) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                launchCameraIntent();
            } else {
                emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf(
                    "ok", false,
                    "error", "Permissão da câmera negada. Use o botão Galeria ou libere a câmera nas configurações."
                )));
            }
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_CAMERA_CAPTURE || requestCode == REQ_GALLERY_PICK) {
            if (resultCode != RESULT_OK) {
                emitOcrStatus(false, "");
                return;
            }
            if (requestCode == REQ_CAMERA_CAPTURE) {
                File photoFile = PhotoCaptureProvider.getCaptureFile(this);
                if (!photoFile.exists() || photoFile.length() == 0) {
                    if (data != null && data.getData() != null) {
                        processImageAndRunOcr(data.getData(), null);
                        return;
                    }
                    emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf("ok", false, "error", "Foto não encontrada após captura.")));
                    return;
                }
                processImageAndRunOcr(null, photoFile);
            } else if (data != null && data.getData() != null) {
                processImageAndRunOcr(data.getData(), null);
            } else {
                emitOcrStatus(false, "");
            }
        }
    }

    private void launchCameraIntent() {
        try {
            File out = PhotoCaptureProvider.getCaptureFile(this);
            if (out.exists()) out.delete();
            Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, PhotoCaptureProvider.CONTENT_URI);
            intent.setClipData(ClipData.newRawUri("ocr_capture", PhotoCaptureProvider.CONTENT_URI));
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent, REQ_CAMERA_CAPTURE);
        } catch (Exception e) {
            emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf(
                "ok", false,
                "error", "Não foi possível abrir a câmera: " + e.getMessage()
            )));
        }
    }

    private void launchGalleryIntent() {
        try {
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("image/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(intent, "Escolher foto da folha"), REQ_GALLERY_PICK);
        } catch (Exception e) {
            emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf(
                "ok", false,
                "error", "Não foi possível abrir a galeria: " + e.getMessage()
            )));
        }
    }

    private void processImageAndRunOcr(Uri galleryUri, File cameraFile) {
        String rawKey = pendingOcrApiKey;
        if (rawKey == null || rawKey.trim().isEmpty()) {
            rawKey = prefs.getString("geminiApiKey", "");
        }
        final String apiKey = rawKey == null ? "" : rawKey.trim();
        emitOcrStatus(true, "1/2 Otimizando foto da folha...");
        executor.submit(() -> {
            try {
                Bitmap bitmap = decodeDownscaledBitmap(galleryUri, cameraFile, 1280);
                if (bitmap == null) {
                    throw new IllegalStateException("Não foi possível ler a imagem selecionada.");
                }
                byte[] jpegBytes;
                try {
                    ByteArrayOutputStream jpegOut = new ByteArrayOutputStream();
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 80, jpegOut);
                    jpegBytes = jpegOut.toByteArray();
                } finally {
                    bitmap.recycle();
                }
                if (jpegBytes == null || jpegBytes.length == 0) {
                    throw new IllegalStateException("Não foi possível comprimir a foto selecionada.");
                }
                String b64 = Base64.encodeToString(jpegBytes, Base64.NO_WRAP);
                jpegBytes = null;

                emitOcrStatus(true, "2/2 Enviando foto para Gemini IA e removendo cifras...");
                Song song = GeminiOcrClient.extractFromSheetImage(b64, "image/jpeg", apiKey);
                emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf("ok", true, "song", song.toMap())));
            } catch (Throwable t) {
                String msg;
                if (t instanceof OutOfMemoryError) {
                    msg = "Memória insuficiente para processar a foto. Tente usar uma imagem menor.";
                } else if (t.getMessage() != null && !t.getMessage().trim().isEmpty()) {
                    msg = t.getMessage();
                } else {
                    msg = "Erro ao processar foto (" + t.getClass().getSimpleName() + ").";
                }
                emitOcrResult(JsonUtil.stringify(JsonUtil.mapOf("ok", false, "error", msg)));
            }
        });
    }

    private Bitmap decodeDownscaledBitmap(Uri uri, File file, int maxDim) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        if (file != null) {
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        } else {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                BitmapFactory.decodeStream(is, null, bounds);
            }
        }

        int srcW = bounds.outWidth;
        int srcH = bounds.outHeight;
        int sample = 1;
        if (srcW > 0 && srcH > 0) {
            while ((srcW / sample) > maxDim * 2 || (srcH / sample) > maxDim * 2) {
                sample *= 2;
            }
        }

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap decoded;
        if (file != null) {
            decoded = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } else {
            try (InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) return null;
                decoded = BitmapFactory.decodeStream(is, null, opts);
            }
        }
        if (decoded == null) return null;

        int rotation = readExifRotation(uri, file);
        int w = decoded.getWidth();
        int h = decoded.getHeight();
        float scale = 1.0f;
        if (w > maxDim || h > maxDim) {
            scale = Math.min((float) maxDim / w, (float) maxDim / h);
        }
        if (rotation == 0 && scale >= 0.99f) {
            return decoded;
        }
        Matrix m = new Matrix();
        if (scale < 0.99f) m.postScale(scale, scale);
        if (rotation != 0) m.postRotate(rotation);
        try {
            Bitmap transformed = Bitmap.createBitmap(decoded, 0, 0, w, h, m, true);
            if (transformed != decoded) decoded.recycle();
            return transformed;
        } catch (Throwable t) {
            decoded.recycle();
            throw t;
        }
    }

    private int readExifRotation(Uri uri, File file) {
        try {
            ExifInterface exif;
            if (file != null) {
                exif = new ExifInterface(file.getAbsolutePath());
            } else {
                try (InputStream is = getContentResolver().openInputStream(uri)) {
                    if (is == null) return 0;
                    exif = new ExifInterface(is);
                }
            }
            int orient = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            switch (orient) {
                case ExifInterface.ORIENTATION_ROTATE_90: return 90;
                case ExifInterface.ORIENTATION_ROTATE_180: return 180;
                case ExifInterface.ORIENTATION_ROTATE_270: return 270;
                default: return 0;
            }
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private void emitOcrStatus(boolean loading, String msg) {
        String json = JsonUtil.stringify(JsonUtil.mapOf("loading", loading, "message", msg == null ? "" : msg));
        evalJs("window.onOcrStatus && window.onOcrStatus(" + JsonUtil.stringify(json) + ")");
    }

    private void emitOcrResult(String json) {
        evalJs("window.onOcrResult && window.onOcrResult(" + JsonUtil.stringify(json) + ")");
    }

    private void evalJs(String js) {
        final String safeJs = js.replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
        runOnUiThread(() -> {
            if (webView == null) return;
            if (!webPageLoaded) {
                pendingJsCalls.add(safeJs);
                return;
            }
            webView.evaluateJavascript(safeJs, null);
        });
    }

    private void flushPendingJs() {
        if (webView == null || pendingJsCalls.isEmpty()) return;
        List<String> copy = new ArrayList<>(pendingJsCalls);
        pendingJsCalls.clear();
        for (String js : copy) {
            webView.evaluateJavascript(js, null);
        }
    }

    public final class OpenLyricsBridge {

        @JavascriptInterface
        public String getPref(String key, String fallback) {
            return prefs.getString(key, fallback == null ? "" : fallback);
        }

        @JavascriptInterface
        public void setPref(String key, String value) {
            prefs.edit().putString(key, value == null ? "" : value).apply();
        }

        @JavascriptInterface
        public void sendUdpCommand(String hostIp, String jsonCmd) {
            if (hostIp == null || hostIp.trim().isEmpty() || jsonCmd == null || jsonCmd.isEmpty()) {
                return;
            }
            final String targetHost = hostIp.trim();
            final byte[] payload = ("OLC_CMD|" + jsonCmd).getBytes(StandardCharsets.UTF_8);
            fastUdpExecutor.submit(() -> {
                try {
                    if (fastUdpSocket == null || fastUdpSocket.isClosed()) {
                        fastUdpSocket = new DatagramSocket();
                        fastUdpSocket.setTrafficClass(0x10);
                    }
                    if (!targetHost.equals(cachedUdpHost) || cachedUdpAddr == null) {
                        cachedUdpAddr = InetAddress.getByName(targetHost);
                        cachedUdpHost = targetHost;
                    }
                    DatagramPacket pkt = new DatagramPacket(payload, payload.length, cachedUdpAddr, LyricsTvServer.DISCOVERY_UDP_PORT);
                    fastUdpSocket.send(pkt);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void discoverTvsAsync() {
            executor.submit(() -> {
                List<Map<String, Object>> list = LanDiscovery.discover(MainActivity.this);
                String json = JsonUtil.stringify(list);
                evalJs("window.onTvsDiscovered && window.onTvsDiscovered(" + JsonUtil.stringify(json) + ")");
            });
        }

        @JavascriptInterface
        public void searchOnlineAsync(String requestId, String query) {
            executor.submit(() -> {
                String resJson;
                try {
                    List<Map<String, Object>> results = LetrasSearchClient.search(query);
                    resJson = JsonUtil.stringify(JsonUtil.mapOf("ok", true, "results", results));
                } catch (Exception e) {
                    resJson = JsonUtil.stringify(JsonUtil.mapOf("ok", false, "error", String.valueOf(e.getMessage())));
                }
                evalJs("window.onNativeCallback && window.onNativeCallback(" + JsonUtil.stringify(requestId) + "," + JsonUtil.stringify(resJson) + ")");
            });
        }

        @JavascriptInterface
        public void fetchOnlineLyricsAsync(String requestId, String payloadJson) {
            executor.submit(() -> {
                String resJson;
                try {
                    Map<String, Object> req = JsonUtil.parseObject(payloadJson);
                    Song song = LetrasSearchClient.fetchLyrics(
                        JsonUtil.getString(req, "provider", "letras"),
                        JsonUtil.getString(req, "dns", ""),
                        JsonUtil.getString(req, "slug", ""),
                        JsonUtil.getString(req, "title", ""),
                        JsonUtil.getString(req, "artist", ""),
                        JsonUtil.getString(req, "plainLyrics", "")
                    );
                    resJson = JsonUtil.stringify(JsonUtil.mapOf("ok", true, "song", song.toMap()));
                } catch (Exception e) {
                    resJson = JsonUtil.stringify(JsonUtil.mapOf("ok", false, "error", String.valueOf(e.getMessage())));
                }
                evalJs("window.onNativeCallback && window.onNativeCallback(" + JsonUtil.stringify(requestId) + "," + JsonUtil.stringify(resJson) + ")");
            });
        }

        @JavascriptInterface
        public String cleanLyricsSync(String rawText) {
            List<Stanza> stanzas = LyricsCleaner.parseAndCleanToStanzas(rawText);
            List<Object> list = new ArrayList<>(stanzas.size());
            for (Stanza s : stanzas) list.add(s.toMap());
            return JsonUtil.stringify(JsonUtil.mapOf("ok", true, "stanzas", list));
        }

        @JavascriptInterface
        public void captureCameraOcr(String apiKey) {
            pendingOcrApiKey = apiKey == null ? "" : apiKey;
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                    launchCameraIntent();
                } else {
                    requestPermissions(new String[] { Manifest.permission.CAMERA }, REQ_CAMERA_PERM);
                }
            });
        }

        @JavascriptInterface
        public void pickGalleryOcr(String apiKey) {
            pendingOcrApiKey = apiKey == null ? "" : apiKey;
            runOnUiThread(() -> launchGalleryIntent());
        }
    }
}

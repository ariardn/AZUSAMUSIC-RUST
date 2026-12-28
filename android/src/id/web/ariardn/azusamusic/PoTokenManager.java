package id.web.ariardn.azusamusic;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * PO token (Proof-of-Origin) lewat BotGuard di WebView tersembunyi.
 *
 * Bukan WebView UI: WebView ini tidak pernah ditampilkan, network
 * loads-nya diblokir, dan satu-satunya tugasnya menjalankan VM
 * BotGuard dari YouTube untuk mint token. Tujuannya menembus flag
 * bot per-IP (LOGIN_REQUIRED di semua client anonim, terbukti di HP
 * Ari 2026-12-28) supaya resolve langsung lolos tanpa proxy.
 * Fallback proxy server tetap ada di core bila jalur ini gagal.
 *
 * Alur (riset publik BgUtils/NewPipe): ambil visitorData WEB ->
 * POST api/jnn/v1/Create (challenge) -> jalankan VM di WebView ->
 * POST api/jnn/v1/GenerateIT (integrity token) -> mint token
 * stream terikat visitorData sekali, lalu token player terikat
 * videoId per lagu. Generator dipakai ulang sampai integrity
 * token kedaluwarsa (TTL dari server, margin 10 menit).
 */
public final class PoTokenManager {
    private static final String TAG = "AzusaPoToken";
    // Kunci publik BotGuard (terlihat di request web player).
    private static final String GOOGLE_API_KEY =
            "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw";
    private static final String REQUEST_KEY = "O43z0dpjhgX20SCx4KAo";
    private static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36"
                    + " (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.3";
    private static final long REQUEST_TIMEOUT_MS = 8000;

    public interface Callback {
        /** pot: {poTokenPlayer, poTokenStream, poVisitorData} atau null. */
        void onResult(JSONObject pot, String error);
    }

    private static PoTokenManager instance;

    public static synchronized PoTokenManager get(Context context) {
        if (instance == null) {
            instance = new PoTokenManager(context.getApplicationContext());
        }
        return instance;
    }

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();

    private WebView webView;
    private boolean initializing = false;
    private boolean ready = false;
    private long expiresAtMs = 0;
    private String visitorData;
    private String streamPot;
    private String lastError;
    private int nextRequestId = 1;
    private final Map<Integer, Callback> mintCallbacks = new HashMap<>();
    private final Map<Integer, String> mintVideoIds = new HashMap<>();
    private final List<Object[]> pending = new ArrayList<>(); // {videoId, Callback}

    private PoTokenManager(Context ctx) {
        this.ctx = ctx;
    }

    /** Panaskan generator di background (dipanggil saat app dibuka). */
    public void warm() {
        ensureInit();
    }

    /**
     * Minta PO token untuk satu lagu. Callback selalu dipanggil
     * (sukses, error bertahap "po:...", atau timeout) supaya jalur
     * pemutaran tidak pernah menggantung menunggu BotGuard.
     */
    public void request(final String videoId, final Callback callback) {
        final boolean isReady;
        synchronized (lock) {
            isReady = ready && System.currentTimeMillis() < expiresAtMs;
            if (!isReady) {
                pending.add(new Object[]{videoId, callback});
            }
        }
        if (isReady) {
            mintPlayer(videoId, callback);
        } else {
            ensureInit();
            main.postDelayed(new Runnable() {
                @Override public void run() {
                    boolean removed;
                    synchronized (lock) {
                        removed = pending.removeIf(
                                p -> p[0].equals(videoId) && p[1] == callback);
                    }
                    if (removed) {
                        callback.onResult(null, "po:timeout-init");
                    }
                }
            }, REQUEST_TIMEOUT_MS);
        }
    }

    private void ensureInit() {
        synchronized (lock) {
            if (initializing) return;
            if (ready && System.currentTimeMillis() < expiresAtMs) return;
            initializing = true;
            ready = false;
        }
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    initOnIo();
                } catch (Exception e) {
                    failInit("po:init-" + shortMsg(e));
                }
            }
        });
    }

    private void initOnIo() throws Exception {
        String vd = fetchVisitorData();
        if (vd == null || vd.isEmpty()) {
            failInit("po:visitor-data-gagal");
            return;
        }
        String challengeJson = fetchChallenge();
        synchronized (lock) {
            visitorData = vd;
        }
        final String html = readAsset();
        main.post(new Runnable() {
            @Override public void run() {
                startWebView(html, challengeJson);
            }
        });
    }

    private void startWebView(String html, final String challengeJson) {
        destroyWebView();
        WebView wv = new WebView(ctx);
        webView = wv;
        wv.getSettings().setJavaScriptEnabled(true);
        wv.getSettings().setBlockNetworkLoads(true);
        wv.getSettings().setUserAgentString(UA);
        wv.addJavascriptInterface(new JsBridge(), "AzusaPo");
        wv.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(
                        "azusaRunBotGuard(" + challengeJson + ")", null);
            }
        });
        wv.loadDataWithBaseURL("https://www.youtube.com", html,
                "text/html", "utf-8", null);
    }

    private final class JsBridge {
        @JavascriptInterface
        public void onBotGuardResponse(final String botguardResponse) {
            io.execute(new Runnable() {
                @Override public void run() {
                    try {
                        JSONArray it = new JSONArray(postWaa("GenerateIT",
                                "[\"" + REQUEST_KEY + "\",\""
                                        + botguardResponse + "\"]"));
                        byte[] integrity = decodeYtBase64(it.getString(0));
                        long ttlSec = it.optLong(1, 3600);
                        synchronized (lock) {
                            expiresAtMs = System.currentTimeMillis()
                                    + Math.max(60, ttlSec - 600) * 1000;
                        }
                        final String bytes = byteArrayLiteral(integrity);
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (webView == null) return;
                                webView.evaluateJavascript(
                                        "window.__azusaIntegrity = new Uint8Array("
                                                + bytes + ")", null);
                                mintStreamFirst();
                            }
                        });
                    } catch (Exception e) {
                        failInit("po:generateit-" + shortMsg(e));
                    }
                }
            });
        }

        @JavascriptInterface
        public void onError(String error) {
            failInit("po:" + error);
        }

        @JavascriptInterface
        public void onMintResult(final int requestId, String byteCsv) {
            Callback cb;
            String videoId;
            synchronized (lock) {
                cb = mintCallbacks.remove(requestId);
                videoId = mintVideoIds.remove(requestId);
            }
            if (cb == null) return;
            try {
                String pot = csvToBase64Url(byteCsv);
                if (videoId == null) {
                    // Mint pertama: token stream terikat visitorData.
                    List<Object[]> toRun;
                    synchronized (lock) {
                        streamPot = pot;
                        ready = true;
                        initializing = false;
                        lastError = null;
                        toRun = new ArrayList<>(pending);
                        pending.clear();
                    }
                    Log.i(TAG, "generator siap");
                    for (Object[] p : toRun) {
                        mintPlayer((String) p[0], (Callback) p[1]);
                    }
                } else {
                    JSONObject out = new JSONObject();
                    synchronized (lock) {
                        out.put("poTokenPlayer", pot);
                        out.put("poTokenStream", streamPot);
                        out.put("poVisitorData", visitorData);
                    }
                    cb.onResult(out, null);
                }
            } catch (Exception e) {
                cb.onResult(null, "po:mint-" + shortMsg(e));
            }
        }

        @JavascriptInterface
        public void onMintError(final int requestId, String error) {
            Callback cb;
            synchronized (lock) {
                cb = mintCallbacks.remove(requestId);
                mintVideoIds.remove(requestId);
            }
            if (cb != null) cb.onResult(null, "po:mint-" + error);
        }
    }

    /** Token stream wajib di-mint pertama sebelum token player. */
    private void mintStreamFirst() {
        final String vd;
        synchronized (lock) {
            vd = visitorData;
        }
        mint(vd, null, new Callback() {
            @Override public void onResult(JSONObject pot, String error) {
                if (error != null) failInit(error);
            }
        });
    }

    private void mintPlayer(String videoId, Callback callback) {
        mint(videoId, videoId, callback);
    }

    private void mint(final String identifier, final String videoId,
                      final Callback callback) {
        final int requestId;
        synchronized (lock) {
            requestId = nextRequestId++;
            mintCallbacks.put(requestId, callback);
            if (videoId != null) mintVideoIds.put(requestId, videoId);
        }
        main.post(new Runnable() {
            @Override public void run() {
                if (webView == null) {
                    synchronized (lock) {
                        mintCallbacks.remove(requestId);
                        mintVideoIds.remove(requestId);
                    }
                    callback.onResult(null, "po:webview-mati");
                    return;
                }
                webView.evaluateJavascript("azusaMint(" + requestId + ","
                        + byteArrayLiteral(
                                identifier.getBytes(StandardCharsets.UTF_8))
                        + ")", null);
            }
        });
        main.postDelayed(new Runnable() {
            @Override public void run() {
                Callback cb;
                synchronized (lock) {
                    cb = mintCallbacks.remove(requestId);
                    mintVideoIds.remove(requestId);
                }
                if (cb != null) cb.onResult(null, "po:mint-timeout");
            }
        }, REQUEST_TIMEOUT_MS);
    }

    private void failInit(String error) {
        List<Object[]> toFail;
        synchronized (lock) {
            initializing = false;
            ready = false;
            lastError = error;
            toFail = new ArrayList<>(pending);
            pending.clear();
        }
        Log.w(TAG, "init gagal: " + error);
        main.post(new Runnable() {
            @Override public void run() {
                destroyWebView();
            }
        });
        for (Object[] p : toFail) {
            ((Callback) p[1]).onResult(null, error);
        }
    }

    private void destroyWebView() {
        if (webView != null) {
            try {
                webView.loadUrl("about:blank");
                webView.destroy();
            } catch (Exception ignored) {
            }
            webView = null;
        }
    }

    // --- HTTP (background thread) ---

    private String fetchVisitorData() throws Exception {
        JSONObject body = new JSONObject();
        JSONObject client = new JSONObject();
        client.put("clientName", "WEB");
        client.put("clientVersion", "2.20251201.00.00");
        client.put("hl", "en");
        client.put("gl", "US");
        body.put("context", new JSONObject().put("client", client));
        String resp = postJson(
                "https://www.youtube.com/youtubei/v1/guide?prettyPrint=false",
                body.toString(), null);
        return new JSONObject(resp).getJSONObject("responseContext")
                .optString("visitorData", "");
    }

    /** Challenge BotGuard -> JSON siap disisipkan ke JS. */
    private String fetchChallenge() throws Exception {
        JSONArray raw = new JSONArray(
                postWaa("Create", "[\"" + REQUEST_KEY + "\"]"));
        JSONArray cd;
        if (raw.length() > 1 && raw.opt(1) instanceof String) {
            cd = new JSONArray(descramble(raw.getString(1)));
        } else {
            cd = raw.getJSONArray(0);
        }
        JSONObject out = new JSONObject();
        out.put("messageId", cd.optString(0));
        JSONObject interp = new JSONObject();
        JSONArray interpArr = cd.optJSONArray(1);
        if (interpArr != null) {
            for (int i = 0; i < interpArr.length(); i++) {
                if (interpArr.opt(i) instanceof String) {
                    interp.put("privateDoNotAccessOrElseSafeScriptWrappedValue",
                            interpArr.getString(i));
                    break;
                }
            }
        }
        out.put("interpreterJavascript", interp);
        out.put("interpreterHash", cd.optString(3));
        out.put("program", cd.optString(4));
        out.put("globalName", cd.optString(5));
        out.put("clientExperimentsStateBlob", cd.optString(7));
        return out.toString();
    }

    private String postWaa(String path, String body) throws Exception {
        Map<String, String> headers = new HashMap<>();
        headers.put("x-goog-api-key", GOOGLE_API_KEY);
        headers.put("x-user-agent", "grpc-web-javascript/0.1");
        headers.put("Content-Type", "application/json+protobuf");
        return postJson("https://www.youtube.com/api/jnn/v1/" + path,
                body, headers);
    }

    private String postJson(String url, String body,
                            Map<String, String> extraHeaders) throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", UA);
        conn.setRequestProperty("Accept", "application/json");
        if (extraHeaders == null || !extraHeaders.containsKey("Content-Type")) {
            conn.setRequestProperty("Content-Type", "application/json");
        }
        if (extraHeaders != null) {
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
        }
        conn.setDoOutput(true);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(body.getBytes(StandardCharsets.UTF_8));
        }
        int code = conn.getResponseCode();
        InputStream in = code >= 400 ? conn.getErrorStream()
                : conn.getInputStream();
        String text = readAll(in);
        conn.disconnect();
        if (code != 200) {
            throw new Exception("http" + code);
        }
        return text;
    }

    private String readAsset() throws Exception {
        try (InputStream in = ctx.getAssets().open("po_token.html")) {
            return readAll(in);
        }
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toString("UTF-8");
    }

    // --- util ---

    private static String descramble(String scrambled) {
        byte[] decoded = decodeYtBase64(scrambled);
        for (int i = 0; i < decoded.length; i++) {
            decoded[i] = (byte) (decoded[i] + 97);
        }
        return new String(decoded, StandardCharsets.UTF_8);
    }

    private static byte[] decodeYtBase64(String s) {
        String mod = s.replace('-', '+').replace('_', '/').replace('.', '=');
        return Base64.decode(mod, Base64.DEFAULT);
    }

    private static String byteArrayLiteral(byte[] bytes) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < bytes.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(bytes[i] & 0xff);
        }
        return sb.append(']').toString();
    }

    private static String csvToBase64Url(String csv) {
        String[] parts = csv.split(",");
        byte[] bytes = new byte[parts.length];
        for (int i = 0; i < parts.length; i++) {
            bytes[i] = (byte) Integer.parseInt(parts[i].trim());
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
                .replace('+', '-').replace('/', '_');
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        if (m == null || m.isEmpty()) m = e.getClass().getSimpleName();
        return m.length() > 60 ? m.substring(0, 60) : m;
    }
}

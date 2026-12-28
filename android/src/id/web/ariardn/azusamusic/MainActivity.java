package id.web.ariardn.azusamusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * Azusa Music — satu Activity, UI programmatic meniru web (mobile).
 * Katalog/auth/sinkron lewat Core (Rust), pemutaran lewat PlayerEngine.
 */
public class MainActivity extends Activity {
    private Store store;
    private PlayerEngine player;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Random random = new Random();

    private FrameLayout root;
    private FrameLayout content;
    private LinearLayout miniPlayer;
    private FrameLayout miniCard;
    private LinearLayout bottomNav;
    private View nowPlayingLayer;
    private String tab = "home";
    private String libraryTab = "playlists";
    private final List<View> contentStack = new ArrayList<View>();
    private boolean inApp = false;

    // Cache katalog per sesi
    private JSONObject homeData, chartsData, moodsData;
    private String searchQuery = "", searchFilter = "all";
    private JSONObject searchData;

    // Antrean putar
    private final List<Store.Song> queue = new ArrayList<Store.Song>();
    private final List<Store.Song> userQueue = new ArrayList<Store.Song>();
    private int qIndex = -1;
    private String queueContext = "";
    private Store.Song current;
    private boolean cuedOnly = false;       // restore: tampil tapi belum play
    private int consecutiveErrors = 0;
    private String lyricsBrowseId = "", relatedBrowseId = "";
    private JSONObject lyricsData;
    private String lyricsForVideoId = "";
    private JSONObject relatedData;
    private String npTab = "song";
    private long sleepAtMs = 0;
    private boolean notifAsked = false;

    // Referensi view yang di-update ticker
    private TextView miniTitle, miniArtist;
    private Ui.Cover miniCover;
    private Ui.Icon miniPlayIcon, miniHeartIcon;
    private ProgressBar miniSpinner;
    private View miniProgressFill;
    private TextView npTitle, npArtist, npPos, npDur, npLyricPreview;
    private Ui.Cover npCover;
    private FrameLayout npFrame;
    private Ui.Cover npBlurCover;
    private Ui.Icon npPlayIcon, npHeartIcon, npShuffleIcon, npRepeatIcon;
    private SeekBar npSeek;
    private boolean npSeeking = false;
    private LinearLayout lyricsBox;
    private ScrollView lyricsScroll;
    private final List<TextView> lyricLines = new ArrayList<TextView>();
    private final List<Long> lyricTimes = new ArrayList<Long>();
    private int activeLyric = -1;

    private static final int REQ_BACKUP = 41, REQ_RESTORE = 42;

    // ================= Lifecycle =================
    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = new Store(this);
        Ui.apply(store.theme, store.accent);
        I18n.lang = store.lang;
        player = PlayerEngine.get(this);
        player.setListener(new PlayerEngine.Listener() {
            @Override public void onStateChanged() { refreshPlayerUi(); }
            @Override public void onTrackEnded() { onEnded(); }
            @Override public void onError(String message) { onPlayError(message); }
            @Override public void onNextRequested() { next(false); }
            @Override public void onPrevRequested() { prev(); }
        });
        applyPlayerSettings();
        // Panaskan visitorData/STS core di background sejak splash,
        // supaya tap pertama tidak membayar request itu.
        player.warmStream();
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        // targetSdk 35 memaksa edge-to-edge: tanpa insets, sapaan/judul
        // halaman tertutup status bar dan nav bawah tertutup gesture bar.
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                v.setPadding(insets.getSystemWindowInsetLeft(),
                        insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(),
                        insets.getSystemWindowInsetBottom());
                return insets;
            }
        });
        setContentView(root);
        styleWindow();
        showSplash();
        handler.post(ticker);
        if (!handleAuthIntent(getIntent())) {
            handler.postDelayed(new Runnable() {
                @Override public void run() { gate(); }
            }, 700);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAuthIntent(intent);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(ticker);
        super.onDestroy();
    }

    private void styleWindow() {
        Window w = getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Ui.BG);
        w.setNavigationBarColor(Ui.BG);
        if (!Ui.dark && Build.VERSION.SDK_INT >= 23) {
            w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        } else {
            w.getDecorView().setSystemUiVisibility(0);
        }
    }

    private void applyPlayerSettings() {
        try {
            player.setSpeed(store.speed);
            player.setVolume(store.volume);
            player.setSponsorBlockEnabled(store.sbOn);
            player.setHighQuality(store.ytHq);
        } catch (Exception ignored) {}
    }

    @Override public void onBackPressed() {
        if (nowPlayingLayer != null) { closeNowPlaying(); return; }
        if (!contentStack.isEmpty()) {
            View v = contentStack.remove(contentStack.size() - 1);
            setContentView2(v);
            return;
        }
        moveTaskToBack(true);
    }

    // ================= Splash & gerbang login =================
    private void showSplash() {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        col.setBackgroundColor(Color.BLACK); // #splash background:#000
        col.addView(logoMark(160)); // .splash-logo 160px
        TextView t = Ui.heading(this, "Azusa Music", 28, Color.WHITE, -0.05f);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
        setRoot(col);
    }

    /** Logo Azusa asli (A hijau + play putih, sama seperti web logo.svg). */
    private View logoMark(int sizeDp) {
        return Ui.logo(this, sizeDp);
    }

    private void setRoot(View v) {
        root.removeAllViews();
        root.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        nowPlayingLayer = null;
    }

    private void gate() {
        if (store.session == null || store.accessToken().isEmpty()) { showLogin(false, null); return; }
        long expiresAt = store.session.optLong("expiresAt", 0);
        long nowSec = System.currentTimeMillis() / 1000;
        // expiresAt bisa detik atau milidetik; normalkan.
        if (expiresAt > 100000000000L) expiresAt /= 1000;
        if (expiresAt > 0 && expiresAt - nowSec < 300) {
            String refresh = store.session.optString("refreshToken");
            if (refresh.isEmpty()) { store.session = null; store.save(); showLogin(false, null); return; }
            JSONObject payload = new JSONObject();
            try { payload.put("refreshToken", refresh); } catch (Exception ignored) {}
            Core.callAsync("authRefresh", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    onSession(data);
                }
                @Override public void onError(String err) {
                    store.session = null; store.save(); showLogin(false, null);
                }
            });
        } else {
            enterApp();
        }
    }

    /** Sesi baru dari login/daftar/google/refresh. */
    private void onSession(JSONObject data) {
        JSONObject session = data.optJSONObject("session");
        if (session == null && data.has("accessToken")) session = data;
        if (session == null) { showLogin(false, I18n.t("error")); return; }
        store.session = session;
        store.save();
        enterApp();
    }

    private void enterApp() {
        String uid = store.userId();
        // Privasi: cache milik akun lain dibersihkan sebelum load.
        boolean ownerMismatch = !store.cacheOwner.isEmpty() && !store.cacheOwner.equals(uid);
        boolean legacyLocal = store.cacheOwner.isEmpty() && store.hasLocalLibrary()
                && !store.migrated(uid);
        // Snapshot data lokal lama SEBELUM syncLoad menimpa cache dengan data server.
        final List<Store.Song> legacyFav = legacyLocal
                ? new ArrayList<Store.Song>(store.favorites) : null;
        final List<Store.Playlist> legacyPls = legacyLocal
                ? new ArrayList<Store.Playlist>(store.playlists) : null;
        final List<Store.SavedItem> legacySav = legacyLocal
                ? new ArrayList<Store.SavedItem>(store.saved) : null;
        if (ownerMismatch) store.clearLibraryCache();
        showLoadingScreen();
        store.syncLoad(new Store.SyncCallback() {
            @Override public void onDone(boolean ok) {
                if (legacyLocal) {
                    // Gabungkan data lokal lama yang belum ada di server, lalu unggah sekali.
                    for (Store.Song s : legacyFav)
                        if (!store.isFavorite(s.videoId)) store.favorites.add(s);
                    for (Store.Playlist p : legacyPls) {
                        boolean exists = false;
                        for (Store.Playlist e : store.playlists)
                            if (e.name.equals(p.name)) { exists = true; break; }
                        if (!exists) {
                            if (!p.id.startsWith("local-"))
                                p.id = "local-" + System.currentTimeMillis() + "-" + p.name.hashCode();
                            store.playlists.add(p);
                        }
                    }
                    for (Store.SavedItem it : legacySav)
                        if (!store.isSaved(it.browseId)) store.saved.add(it);
                    store.save();
                    store.pushAllLibrary();
                    store.setMigrated(uid);
                }
                store.cacheOwner = uid;
                store.save();
                Ui.apply(store.theme, store.accent);
                I18n.lang = store.lang;
                applyPlayerSettings();
                restoreQueue();
                inApp = true;
                buildShell();
                showTab("home");
            }
        });
    }

    private void showLoadingScreen() {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        col.setBackgroundColor(Ui.BG);
        col.addView(logoMark(64));
        ProgressBar pb = new ProgressBar(this);
        LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = Ui.dp(this, 20);
        col.addView(pb, p);
        TextView t = Ui.text(this, I18n.t("loading"), 14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));
        setRoot(col);
    }

    private EditText input(String hint, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(Ui.MUTED);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(15);
        e.setTypeface(Ui.font(this, 400));
        e.setLetterSpacing(-0.01f);
        e.setSingleLine(true);
        e.setBackground(Ui.roundStroke(Ui.BG, Ui.BORDER, 10, this));
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 10), Ui.dp(this, 14), Ui.dp(this, 10));
        e.setMinHeight(Ui.dp(this, 48));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
    }

    private TextView fieldLabel(String label) {
        TextView t = Ui.text(this, label, 13, Ui.TEXT, true);
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 6)); // #auth-form label margin 12/6
        return t;
    }

    private void showLogin(final boolean register, String error) {
        inApp = false;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout col = Ui.col(this);
        int pad = Ui.dp(this, 20); // #auth padding 20
        col.setPadding(pad, pad, pad, pad);
        col.setGravity(Gravity.CENTER);
        scroll.addView(col);

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.roundStroke(Ui.CARD, Ui.BORDER, 20, this));
        card.setElevation(Ui.dp(this, 12)); // --shadow 0 8px 24px rgba(0,0,0,.5)
        card.setPadding(Ui.dp(this, 28), Ui.dp(this, 32), Ui.dp(this, 28), Ui.dp(this, 32));
        card.addView(logoMark(72)); // .auth-logo 72px radius16
        TextView title = Ui.heading(this, I18n.t(register ? "create_account" : "login_title"), 26, Ui.TEXT, -0.02f);
        title.setGravity(Gravity.CENTER);
        card.addView(title, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, 0));
        TextView sub = Ui.text(this, I18n.t("login_sub"), 14, Ui.MUTED, false);
        sub.setLineSpacing(0, 1.55f);
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, Ui.dp(this, 22)));

        final TextView errorBox = Ui.text(this, error == null ? "" : error, 13.5f, 0xFFFF8A8A, false);
        errorBox.setLineSpacing(0, 1.5f);
        errorBox.setBackground(Ui.round(0x1FFF5050, 10, this));
        errorBox.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        errorBox.setVisibility(error == null || error.isEmpty() ? View.GONE : View.VISIBLE);
        card.addView(errorBox, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        TextView google = Ui.text(this, "G   " + I18n.t("continue_google"), 15, 0xFF1F1F1F, true);
        google.setGravity(Gravity.CENTER);
        google.setBackground(Ui.round(Color.WHITE, 999, this));
        google.setMinHeight(Ui.dp(this, 48));
        google.setOnClickListener(v -> startGoogleLogin(errorBox));
        card.addView(google, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 48)));

        LinearLayout divider = Ui.row(this);
        View line1 = new View(this); line1.setBackgroundColor(Ui.BORDER);
        View line2 = new View(this); line2.setBackgroundColor(Ui.BORDER);
        TextView or = Ui.text(this, I18n.t("or"), 13, Ui.MUTED, false);
        or.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        divider.addView(line1, Ui.lp(0, Math.max(1, Ui.dp(this, 1))));
        ((LinearLayout.LayoutParams) line1.getLayoutParams()).weight = 1;
        divider.addView(or);
        divider.addView(line2, Ui.lp(0, Math.max(1, Ui.dp(this, 1))));
        ((LinearLayout.LayoutParams) line2.getLayoutParams()).weight = 1;
        card.addView(divider, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 18)));

        final EditText nameInput = input(I18n.t("name_placeholder"), false);
        if (register) {
            card.addView(fieldLabel(I18n.t("display_name")));
            card.addView(nameInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));
        }
        card.addView(fieldLabel(I18n.t("email")));
        final EditText emailInput = input(I18n.t("email_placeholder"), false);
        emailInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        card.addView(emailInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));
        card.addView(fieldLabel(I18n.t("password")));
        final EditText passInput = input(I18n.t("password_placeholder"), true);
        card.addView(passInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));

        final TextView submit = Ui.pill(this, register ? I18n.t("register") : I18n.t("login"), true, null);
        submit.setTextSize(16);
        submit.setOnClickListener(v -> {
            String email = emailInput.getText().toString().trim();
            String pass = passInput.getText().toString();
            if (email.isEmpty() || pass.isEmpty()) {
                showError(errorBox, I18n.t("email_password_required"));
                return;
            }
            submit.setEnabled(false);
            submit.setText(I18n.t("loading"));
            JSONObject payload = new JSONObject();
            try {
                payload.put("email", email);
                payload.put("password", pass);
                if (register) payload.put("name", nameInput.getText().toString().trim());
            } catch (Exception ignored) {}
            Core.callAsync(register ? "authSignup" : "authLogin", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    if (register && data.optBoolean("needsConfirm")) {
                        showLogin(false, I18n.t("check_email"));
                        return;
                    }
                    onSession(data);
                }
                @Override public void onError(String err) {
                    submit.setEnabled(true);
                    submit.setText(register ? I18n.t("register") : I18n.t("login"));
                    showError(errorBox, friendlyAuthError(err));
                }
            });
        });
        card.addView(submit, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 50), 0, Ui.dp(this, 18), 0, 0));

        if (!register) {
            TextView forgot = Ui.text(this, I18n.t("forgot_password"), 14, Ui.MUTED, true);
            forgot.setGravity(Gravity.CENTER);
            forgot.setMinHeight(Ui.dp(this, 40));
            forgot.setGravity(Gravity.CENTER);
            forgot.setPadding(0, Ui.dp(this, 18), 0, 0);
            forgot.setOnClickListener(v -> {
                String email = emailInput.getText().toString().trim();
                if (email.isEmpty()) { showError(errorBox, I18n.t("fill_email_first")); return; }
                JSONObject payload = new JSONObject();
                try { payload.put("email", email); } catch (Exception ignored) {}
                Core.callAsync("authRecover", payload, new Core.Callback() {
                    @Override public void onOk(JSONObject data) { toast(I18n.t("reset_sent")); }
                    @Override public void onError(String err) { showError(errorBox, friendlyAuthError(err)); }
                });
            });
            card.addView(forgot);
        }
        TextView toggle = Ui.text(this, register ? I18n.t("have_account") : I18n.t("no_account"),
                14, Ui.TEXT, true);
        toggle.setGravity(Gravity.CENTER);
        toggle.setMinHeight(Ui.dp(this, 40));
        toggle.setPadding(0, Ui.dp(this, 6), 0, 0);
        toggle.setOnClickListener(v -> showLogin(!register, null));
        card.addView(toggle);

        LinearLayout.LayoutParams cardLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        cardLp.gravity = Gravity.CENTER;
        col.addView(card, cardLp);
        setRoot(scroll);
    }

    private void showError(TextView box, String msg) {
        box.setText(msg);
        box.setVisibility(View.VISIBLE);
    }

    private String friendlyAuthError(String err) {
        if (err == null || err.isEmpty()) return I18n.t("error");
        String low = err.toLowerCase(Locale.US);
        if (low.contains("invalid login") || low.contains("invalid credentials"))
            return I18n.t("auth_wrong");
        if (low.contains("email not confirmed"))
            return I18n.t("auth_unconfirmed");
        if (low.contains("already registered") || low.contains("already exists"))
            return I18n.t("auth_registered");
        if (low.contains("password") && (low.contains("least") || low.contains("weak")
                || low.contains("short") || low.contains("6")))
            return I18n.t("auth_password_short");
        if (low.contains("provider") && low.contains("not enabled"))
            return I18n.t("auth_provider_off");
        if (low.contains("rate limit") || low.contains("too many"))
            return I18n.t("auth_rate_limit");
        return err;
    }

    private void startGoogleLogin(final TextView errorBox) {
        // Verifier lama tidak boleh mengikat callback berikutnya.
        store.codeVerifier = "";
        store.save();
        Core.callAsync("authGoogleUrl", new JSONObject(), new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                String url = data.optString("url");
                if (url.isEmpty() || data.optString("codeVerifier").isEmpty()) {
                    showError(errorBox, I18n.t("error"));
                    return;
                }
                store.codeVerifier = data.optString("codeVerifier");
                store.save();
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    store.codeVerifier = "";
                    store.save();
                    showError(errorBox, I18n.t("no_browser"));
                }
            }
            @Override public void onError(String err) { showError(errorBox, friendlyAuthError(err)); }
        });
    }

    /**
     * Deep link callback login Google. Hanya azusa://auth-callback?code=...
     * (PKCE) dari login yang dimulai perangkat ini yang diterima; token
     * mentah access_token/refresh_token di query/fragment ditolak total
     * (login CSRF). Keputusan validasi ada di Rust
     * (authCallbackDecision, ter-unit-test); di sini hanya fakta URI.
     * Return false = abaikan, pemanggil menjalankan gate() seperti biasa
     * dan sesi yang ada tidak diubah.
     */
    private boolean handleAuthIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri uri = intent.getData();
        if (!"azusa".equals(uri.getScheme())) return false;
        String fragment = uri.getFragment() == null ? "" : uri.getFragment();
        String code = uri.getQueryParameter("code");
        String errDesc = uri.getQueryParameter("error_description");
        if (errDesc == null || errDesc.isEmpty()) {
            errDesc = fragmentParam(fragment, "error_description");
        }
        boolean rawToken = uri.getQueryParameter("access_token") != null
                || uri.getQueryParameter("refresh_token") != null
                || fragmentParam(fragment, "access_token") != null
                || fragmentParam(fragment, "refresh_token") != null;
        String decision = "ignore";
        try {
            JSONObject facts = new JSONObject();
            facts.put("scheme", uri.getScheme());
            facts.put("host", uri.getHost() == null ? "" : uri.getHost());
            facts.put("hasCode", code != null && !code.isEmpty());
            facts.put("rawToken", rawToken);
            facts.put("hasError", errDesc != null && !errDesc.isEmpty());
            facts.put("verifierPending",
                    store.codeVerifier != null && !store.codeVerifier.isEmpty());
            facts.put("hasSession", !store.accessToken().isEmpty());
            // Panggilan native sinkron murni (tanpa network): aman di main thread.
            JSONObject envelope = new JSONObject(
                    Core.nativeCall("authCallbackDecision", facts.toString()));
            if (envelope.optBoolean("ok", false)) {
                decision = envelope.optJSONObject("data") == null ? "ignore"
                        : envelope.optJSONObject("data").optString("decision", "ignore");
            }
        } catch (Exception ignored) {
            decision = "ignore"; // gagal validasi = tolak (fail closed)
        }
        if ("error".equals(decision)) {
            store.codeVerifier = "";
            store.save();
            showLogin(false, errDesc);
            return true;
        }
        if (!"exchange".equals(decision)) return false;
        // Sekali pakai: verifier dibersihkan SEBELUM exchange, jadi gagal
        // pun callback yang sama tidak bisa diputar ulang.
        final String verifier = store.codeVerifier;
        store.codeVerifier = "";
        store.save();
        showLoadingScreen();
        JSONObject payload = new JSONObject();
        try {
            payload.put("code", code);
            payload.put("codeVerifier", verifier);
        } catch (Exception ignored) {}
        Core.callAsync("authGoogleExchange", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) { onSession(data); }
            @Override public void onError(String err) {
                showLogin(false, friendlyAuthError(err));
            }
        });
        return true;
    }

    /** Nilai parameter fragment "a=1&b=2", atau null bila tidak ada. */
    private static String fragmentParam(String fragment, String key) {
        if (fragment == null || fragment.isEmpty()) return null;
        for (String pair : fragment.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && key.equals(Uri.decode(pair.substring(0, eq)))) {
                return Uri.decode(pair.substring(eq + 1));
            }
        }
        return null;
    }

    private void logout() {
        String token = store.accessToken();
        if (!token.isEmpty()) {
            JSONObject payload = new JSONObject();
            try { payload.put("accessToken", token); } catch (Exception ignored) {}
            Core.callAsync("authLogout", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {}
                @Override public void onError(String err) {}
            });
        }
        try { player.stop(); } catch (Exception ignored) {}
        store.codeVerifier = "";
        store.session = null;
        store.cacheOwner = "";
        store.clearLibraryCache();
        store.save();
        queue.clear(); userQueue.clear(); qIndex = -1; current = null;
        homeData = null; chartsData = null; moodsData = null; searchData = null;
        showLogin(false, null);
    }

    // ================= Kerangka utama =================
    private void buildShell() {
        LinearLayout shell = Ui.col(this);
        shell.setBackgroundColor(Ui.BG);
        content = new FrameLayout(this);
        shell.addView(content, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0));
        ((LinearLayout.LayoutParams) content.getLayoutParams()).weight = 1;
        miniPlayer = buildMiniPlayer();
        shell.addView(miniPlayer);
        bottomNav = buildBottomNav();
        shell.addView(bottomNav);
        setRoot(shell);
        contentStack.clear();
        refreshPlayerUi();
    }

    private void setContentView2(View v) {
        if (content == null) return;
        content.removeAllViews();
        content.addView(v, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    /** Ganti konten; push=true simpan layar sebelumnya untuk Back. */
    private void setContent(View v, boolean push) {
        if (push && content != null && content.getChildCount() > 0) {
            contentStack.add(content.getChildAt(0));
        }
        setContentView2(v);
    }

    private LinearLayout buildBottomNav() {
        LinearLayout nav = Ui.row(this);
        // #nav-mobile: linear-gradient(0deg,var(--bg) 40%, bg 85% transparan), h --navm-h 64
        nav.setBackground(Ui.navGradient(this));
        nav.setMinimumHeight(Ui.dp(this, Ui.NAVM_H));
        String[][] items = {
                {"home", "home", I18n.t("home")},
                {"search", "search", I18n.t("search")},
                {"charts", "chart", I18n.t("charts")},
                {"library", "library", I18n.t("library")},
                {"settings", "sliders", I18n.t("settings")}};
        for (final String[] it : items) {
            boolean active = it[0].equals(tab);
            LinearLayout cell = Ui.col(this);
            cell.setGravity(Gravity.CENTER);
            cell.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            cell.setMinimumHeight(Ui.dp(this, Ui.NAVM_H));
            Ui.Icon icon = Ui.icon(this, it[1], 24, active ? Ui.TEXT : Ui.MUTED);
            LinearLayout.LayoutParams ip = Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24));
            ip.gravity = Gravity.CENTER_HORIZONTAL;
            cell.addView(icon, ip);
            TextView label = Ui.textW(this, it[2], 10, active ? Ui.TEXT : Ui.MUTED, 600);
            label.setGravity(Gravity.CENTER);
            cell.addView(label, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
            cell.setOnClickListener(v -> showTab(it[0]));
            LinearLayout.LayoutParams cp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.weight = 1;
            nav.addView(cell, cp);
        }
        return nav;
    }

    private void showTab(String name) {
        tab = name;
        contentStack.clear();
        if (bottomNav != null && bottomNav.getParent() instanceof ViewGroup) {
            ViewGroup parent = (ViewGroup) bottomNav.getParent();
            int idx = parent.indexOfChild(bottomNav);
            parent.removeView(bottomNav);
            bottomNav = buildBottomNav();
            parent.addView(bottomNav, idx);
        }
        if ("home".equals(name)) setContent(buildHome(), false);
        else if ("search".equals(name)) setContent(buildSearch(), false);
        else if ("charts".equals(name)) setContent(buildCharts(), false);
        else if ("library".equals(name)) setContent(buildLibrary(), false);
        else setContent(buildSettings(), false);
    }

    /** Terapkan tema/aksen/bahasa: rebuild shell + tab aktif. */
    private void rebuildUi() {
        Ui.apply(store.theme, store.accent);
        I18n.lang = store.lang;
        root.setBackgroundColor(Ui.BG);
        styleWindow();
        buildShell();
        showTab(tab);
        store.save();
        store.pushSettings();
    }

    private ScrollView pageScroll(LinearLayout col) {
        return pageScroll(col, tab);
    }

    /** #main web: linear-gradient(180deg, hsl(--tint,14%,13%),
     *  var(--main-bg) 200px); --tint = hueFrom(key) per rute/sapaan/id
     *  (applyTint di app.js). Terang: hsl(--tint,30%,88%) -> main 280px. */
    private ScrollView pageScroll(LinearLayout col, String tintKey) {
        ScrollView s = new ScrollView(this);
        s.setBackground(Ui.mainGradient(this, tintKey));
        s.setFillViewport(true);
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 18), Ui.dp(this, 16), Ui.dp(this, 30));
        s.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    private TextView sectionTitle(String title) {
        // .shelf-title 22px/800 ls-0.03 margin-bottom14; .shelf margin-bottom34
        // (24 atas + 10 bawah rak = 34 antar-rak)
        TextView t = Ui.heading(this, title, 22, Ui.TEXT, -0.03f);
        t.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 14));
        return t;
    }

    private View loadingView() {
        // skeletonHTML web: judul 180x22 + 3 rak (judul 180x22,
        // kartu 160x160), .skeleton shimmer 90deg card/card-hover 1.4s.
        LinearLayout col = Ui.col(this);
        col.addView(Ui.skeleton(this, 180, 22));
        for (int shelf = 0; shelf < 3; shelf++) {
            col.addView(Ui.skeleton(this, 180, 22),
                    Ui.lpM(ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            0, Ui.dp(this, 24), 0, Ui.dp(this, 12)));
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = Ui.row(this);
            for (int i = 0; i < 6; i++) {
                Ui.Skeleton card = Ui.skeleton(this, 160, 160);
                LinearLayout.LayoutParams cp = Ui.lp(Ui.dp(this, 160), Ui.dp(this, 160));
                if (i > 0) cp.leftMargin = Ui.dp(this, 12);
                row.addView(card, cp);
            }
            hs.addView(row);
            col.addView(hs);
        }
        col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 32));
        return col;
    }

    private View errorView(String msg, final Runnable retry) {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        TextView t = Ui.text(this, msg == null || msg.isEmpty() ? I18n.t("error") : msg,
                14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        col.addView(t);
        // Tombol Coba lagi hanya bila handler retry benar-benar ada.
        if (retry != null) {
            TextView btn = Ui.pill(this, I18n.t("retry"), true, v -> retry.run());
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.CENTER_HORIZONTAL;
            p.topMargin = Ui.dp(this, 14);
            col.addView(btn, p);
        }
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 32), Ui.dp(this, 16), Ui.dp(this, 32));
        return col;
    }

    /** Empty-state spesifik ala web: ikon + judul + penjelasan + CTA (bila ada). */
    private View emptyView(String icon, String title, String sub,
                           String ctaLabel, final Runnable cta) {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(Ui.round(Ui.HOVER_STRONG, 999, this));
        icBox.setLayoutParams(Ui.lp(Ui.dp(this, 64), Ui.dp(this, 64)));
        Ui.Icon ic = Ui.icon(this, icon, 28, Ui.MUTED);
        icBox.addView(ic, new FrameLayout.LayoutParams(
                Ui.dp(this, 28), Ui.dp(this, 28), Gravity.CENTER));
        LinearLayout.LayoutParams icp = Ui.lp(Ui.dp(this, 64), Ui.dp(this, 64));
        icp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(icBox, icp);
        TextView t = Ui.heading(this, title, 19, Ui.TEXT, -0.02f);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, 0));
        if (sub != null && !sub.isEmpty()) {
            TextView st = Ui.textW(this, sub, 13.5f, Ui.MUTED, 500);
            st.setLineSpacing(0, 1.55f);
            st.setGravity(Gravity.CENTER);
            col.addView(st, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        }
        if (ctaLabel != null && cta != null) {
            TextView btn = Ui.pill(this, ctaLabel, true, v -> cta.run());
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.gravity = Gravity.CENTER_HORIZONTAL;
            p.topMargin = Ui.dp(this, 12);
            col.addView(btn, p);
        }
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 56), Ui.dp(this, 16), Ui.dp(this, 56));
        return col;
    }

    private String fmt(String key, Object... args) {
        return String.format(Locale.US, I18n.t(key), args);
    }

    private void toastFav(boolean now) {
        toast(I18n.t(now ? "added_favorite" : "removed_favorite"));
    }

    private void toast(String msg) {
        toast(msg, Toast.LENGTH_SHORT);
    }

    private void toastLong(String msg) {
        toast(msg, Toast.LENGTH_LONG);
    }

    private void toast(String msg, int duration) {
        Toast toast = Toast.makeText(this, msg, duration);
        View v = toast.getView();
        if (v != null) {
            v.setBackground(Ui.round(0xFF2A2A2A, 10, this));
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View child = g.getChildAt(i);
                    if (child instanceof TextView) {
                        ((TextView) child).setTextColor(Color.WHITE);
                        ((TextView) child).setTypeface(Ui.font(this, 500));
                        ((TextView) child).setLetterSpacing(-0.01f);
                        ((TextView) child).setTextSize(14);
                        ((TextView) child).setPadding(Ui.dp(this, 22), Ui.dp(this, 13),
                                Ui.dp(this, 22), Ui.dp(this, 13));
                    }
                }
            }
        }
        toast.show();
    }

    // ================= Item katalog =================
    private Store.Song songOf(JSONObject item) { return Store.Song.fromRow(item); }

    private boolean isPlayable(JSONObject item) {
        String type = item.optString("type");
        return ("song".equals(type) || "video".equals(type))
                && !item.optString("videoId").isEmpty();
    }

    private void onItemClick(JSONObject item) {
        if (isPlayable(item)) {
            playSingle(songOf(item), true);
            return;
        }
        if (nowPlayingLayer != null) closeNowPlaying();
        String browseId = item.optString("browseId");
        String playlistId = item.optString("playlistId");
        if (!browseId.isEmpty()) {
            openCatalogDetail(browseId, item.optString("params"), item);
        } else if (!playlistId.isEmpty()) {
            openCatalogDetail("VL" + playlistId, item.optString("params"), item);
        }
    }

    /** Kartu rak horizontal 148dp. */
    private View itemCard(final JSONObject item) {
        LinearLayout card = Ui.col(this);
        // .card web: tanpa latar (hover saja), radius-lg, padding mobile 10
        card.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        boolean artist = "artist".equals(item.optString("type"));
        String thumb = item.optString("thumbnail");
        if ((thumb.isEmpty() || "null".equals(thumb))
                && !item.optString("videoId").isEmpty())
            thumb = "https://i.ytimg.com/vi/" + item.optString("videoId")
                    + "/hqdefault.jpg";
        Ui.Cover cover = Ui.cover(this, thumb, 136, artist);
        cover.setRadiusDp(8);
        cover.setElevation(Ui.dp(this, 8)); // .card .art shadow --shadow
        card.addView(cover, Ui.lp(Ui.dp(this, 136), Ui.dp(this, 136)));
        String titleText = item.optString("title");
        if (titleText.isEmpty() || "null".equals(titleText))
            titleText = I18n.t("untitled");
        TextView title = Ui.ellipsize(Ui.text(this, titleText, 15, Ui.TEXT, true), 1);
        title.setLineSpacing(0, 1.3f);
        card.addView(title, Ui.lpM(Ui.dp(this, 136), ViewGroup.LayoutParams.WRAP_CONTENT,
                0, Ui.dp(this, 12), 0, 0));
        String sub = item.optString("subtitle");
        if (sub.isEmpty() || "null".equals(sub)) sub = songOf(item).artist;
        if (sub.isEmpty()) sub = I18n.t("unknown_artist");
        TextView subView = Ui.ellipsize(Ui.text(this, sub, 13, Ui.MUTED, false), 2);
        subView.setLineSpacing(0, 1.4f);
        card.addView(subView, Ui.lpM(Ui.dp(this, 136), ViewGroup.LayoutParams.WRAP_CONTENT,
                0, Ui.dp(this, 5), 0, 0));
        card.setOnClickListener(v -> onItemClick(item));
        if (isPlayable(item)) {
            card.setOnLongClickListener(v -> { showSongMenu(songOf(item)); return true; });
        }
        return card;
    }

    private View songCard(Store.Song song) {
        JSONObject item = new JSONObject();
        try {
            item.put("type", "song"); item.put("videoId", song.videoId);
            item.put("title", song.title); item.put("subtitle", song.artist);
            item.put("thumbnail", song.coverUrl());
        } catch (Exception ignored) {}
        return itemCard(item);
    }

    /** Baris lagu: cover 48 radius 6, judul/artis, durasi, menu. */
    private View songRow(final Store.Song song, int number, final Runnable onClick) {
        return songRowFull(song, number, null, onClick, null);
    }

    /** Baris lagu dengan aksi menu konteks khusus (playlist/antrean). */
    private View songRowMenu(final Store.Song song, int number, final Runnable onClick,
                             final Runnable menuAction) {
        return songRowFull(song, number, null, onClick, menuAction);
    }

    private View songRowFull(final Store.Song song, int number, String subtitle,
                             final Runnable onClick, final Runnable menuAction) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8));
        row.setBackground(Ui.round(Color.TRANSPARENT, Ui.RADIUS_SM, this));
        boolean active = current != null && song.videoId.equals(current.videoId);
        if (active) row.setBackground(Ui.round(Ui.HOVER, Ui.RADIUS_SM, this)); // .track.playing
        if (number > 0) {
            TextView num = Ui.text(this, String.valueOf(number), 13, Ui.MUTED, false);
            num.setGravity(Gravity.CENTER);
            row.addView(num, Ui.lp(Ui.dp(this, 22), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        Ui.Cover cover = Ui.cover(this, song.coverUrl(), 40, false);
        cover.setRadiusDp(4);
        LinearLayout.LayoutParams covP = Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40));
        if (number > 0) covP.leftMargin = Ui.dp(this, 10);
        row.addView(cover, covP);
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.ellipsize(Ui.textW(this,
                song.title.isEmpty() ? I18n.t("untitled") : song.title, 14,
                active ? Ui.ACCENT : Ui.TEXT, 500), 1));
        String subText = subtitle == null ? song.artist : subtitle;
        if (subText.isEmpty()) subText = I18n.t("unknown_artist");
        TextView subT = Ui.ellipsize(Ui.text(this, subText, 13, Ui.MUTED, false), 1);
        texts.addView(subT, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 10);
        row.addView(texts, tp);
        if (!song.duration.isEmpty()) {
            TextView dur = Ui.text(this, song.duration, 12, Ui.MUTED, false);
            row.addView(dur, Ui.lpM(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 6), 0, Ui.dp(this, 2), 0));
        }
        row.addView(Ui.iconButton(this, "more", 18, Ui.MUTED,
                v -> { if (menuAction != null) menuAction.run(); else showSongMenu(song); }));
        row.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return row;
    }

    private View itemRow(final JSONObject item) {
        if (isPlayable(item)) {
            final Store.Song song = songOf(item);
            return songRow(song, 0, () -> playSingle(song, true));
        }
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 6), Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8));
        boolean artist = "artist".equals(item.optString("type"));
        Ui.Cover cover = Ui.cover(this, item.optString("thumbnail"), 40, artist);
        cover.setRadiusDp(4);
        row.addView(cover, Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.ellipsize(Ui.textW(this, item.optString("title"), 14, Ui.TEXT, 500), 1));
        String sub = item.optString("subtitle");
        if (!sub.isEmpty()) texts.addView(Ui.ellipsize(Ui.text(this, sub, 13, Ui.MUTED, false), 1),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 10);
        row.addView(texts, tp);
        row.setOnClickListener(v -> onItemClick(item));
        return row;
    }

    /** Rak horizontal dari daftar view kartu. */
    private View shelf(List<View> cards) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = Ui.row(this);
        row.setGravity(Gravity.TOP);
        for (int i = 0; i < cards.size(); i++) {
            LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, 156),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            row.addView(cards.get(i), p);
        }
        row.setPadding(0, 0, 0, Ui.dp(this, 8)); // .carousel padding-bottom 8
        hs.addView(row);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.bottomMargin = Ui.dp(this, 10);
        hs.setLayoutParams(hp);
        return hs;
    }

    private View shelfItems(JSONArray items) {
        List<View> cards = new ArrayList<View>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item != null) cards.add(itemCard(item));
        }
        return shelf(cards);
    }

    private View shelfSongs(List<Store.Song> songs, final List<Store.Song> contextList,
                            final String context) {
        List<View> cards = new ArrayList<View>();
        for (int i = 0; i < songs.size(); i++) {
            final int idx = i;
            View card = songCard(songs.get(i));
            if (contextList != null) {
                card.setOnClickListener(v -> playFromList(contextList, idx, context, true));
            }
            cards.add(card);
        }
        return shelf(cards);
    }

    /** Section katalog: list=true baris vertikal maks 25, selainnya rak. */
    private void addSection(LinearLayout col, JSONObject section) {
        JSONArray items = section.optJSONArray("items");
        if (items == null || items.length() == 0) return;
        String title = section.optString("title");
        if (!title.isEmpty()) col.addView(sectionTitle(title));
        if (section.optBoolean("list")) {
            int max = Math.min(items.length(), 25);
            for (int i = 0; i < max; i++) {
                JSONObject item = items.optJSONObject(i);
                if (item != null) col.addView(itemRow(item));
            }
        } else {
            col.addView(shelfItems(items));
        }
    }

    private void addSections(LinearLayout col, JSONArray sections) {
        if (sections == null) return;
        for (int i = 0; i < sections.length(); i++) {
            JSONObject s = sections.optJSONObject(i);
            if (s != null) addSection(col, s);
        }
    }

    /** Periode sapaan dari core Rust; Java hanya mengirim jam lokal
     *  perangkat dan me-render hasilnya (batas jam = logika di Rust). */
    private String greetingPeriod() {
        try {
            Calendar now = Calendar.getInstance();
            JSONObject payload = new JSONObject();
            payload.put("hour", now.get(Calendar.HOUR_OF_DAY));
            payload.put("minute", now.get(Calendar.MINUTE));
            String period = Core.call("greeting", payload).optString("period", "");
            if (!period.isEmpty()) return period;
        } catch (Exception ignored) { }
        return "night";
    }

    // ================= Beranda =================
    private View buildHome() {
        LinearLayout col = Ui.col(this);
        String period = greetingPeriod();
        ScrollView scroll = pageScroll(col, "greet_" + period);

        SimpleDateFormat df = new SimpleDateFormat("EEEE, d MMMM",
                "en".equals(I18n.lang) ? Locale.US : new Locale("id", "ID"));
        TextView date = Ui.textW(this, df.format(new Date()), 13, Ui.MUTED, 600);
        col.addView(date);
        String greet = I18n.t("greet_" + period);
        String name = store.displayName();
        TextView hello = Ui.heading(this, greet + (name.isEmpty() ? "" : ", " + name), 28, Ui.TEXT, -0.045f);
        col.addView(hello, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, Ui.dp(this, 6)));

        final LinearLayout personal = Ui.col(this);
        col.addView(personal);
        buildPersonalShelves(personal);

        final LinearLayout catalog = Ui.col(this);
        col.addView(catalog);
        if (homeData != null) {
            JSONArray homeSections = homeData.optJSONArray("sections");
            if (homeSections == null || homeSections.length() == 0) {
                catalog.addView(emptyView("note", I18n.t("empty_detail_title"),
                        I18n.t("check_connection"), I18n.t("retry"),
                        () -> { homeData = null; showTab("home"); }));
            } else {
                addSections(catalog, homeSections);
            }
        } else {
            catalog.addView(loadingView());
            Core.callAsync("home", new JSONObject(), new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    homeData = data;
                    catalog.removeAllViews();
                    JSONArray homeSections = data.optJSONArray("sections");
                    if (homeSections == null || homeSections.length() == 0) {
                        catalog.addView(emptyView("note", I18n.t("empty_detail_title"),
                                I18n.t("check_connection"), I18n.t("retry"),
                                () -> { homeData = null; showTab("home"); }));
                    } else {
                        addSections(catalog, homeSections);
                    }
                }
                @Override public void onError(String err) {
                    catalog.removeAllViews();
                    catalog.addView(errorView(err, () -> showTab("home")));
                }
            });
        }
        return scroll;
    }

    private Store.Song topArtistSeed() {
        Map<String, Integer> counts = new HashMap<String, Integer>();
        Map<String, Store.Song> seed = new HashMap<String, Store.Song>();
        List<Store.Song> pool = new ArrayList<Store.Song>();
        pool.addAll(store.favorites);
        pool.addAll(store.history);
        for (Store.Song s : pool) {
            if (s.artist.isEmpty()) continue;
            Integer c = counts.get(s.artist);
            counts.put(s.artist, c == null ? 1 : c + 1);
            if (!seed.containsKey(s.artist)) seed.put(s.artist, s);
        }
        String best = null;
        int bestCount = 0;
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            if (e.getValue() > bestCount) { bestCount = e.getValue(); best = e.getKey(); }
        }
        return bestCount >= 3 ? seed.get(best) : null;
    }

    private void buildPersonalShelves(final LinearLayout col) {
        // Karena kamu dengar {artis}
        final Store.Song seed = topArtistSeed();
        if (seed != null) {
            final LinearLayout box = Ui.col(this);
            col.addView(box);
            JSONObject payload = new JSONObject();
            try { payload.put("videoId", seed.videoId); } catch (Exception ignored) {}
            Core.callAsync("next", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    List<Store.Song> songs = songsFromQueue(data.optJSONArray("queue"));
                    if (songs.isEmpty()) return;
                    box.addView(sectionTitle(I18n.t("because_you_listen") + seed.artist));
                    box.addView(shelfSongs(songs, songs, I18n.t("because_you_listen") + seed.artist));
                }
                @Override public void onError(String err) {}
            });
        }
        // Baru diputar (6 baris)
        if (!store.history.isEmpty()) {
            col.addView(sectionTitle(I18n.t("recently_played")));
            final List<Store.Song> recent = new ArrayList<Store.Song>(
                    store.history.subList(0, Math.min(6, store.history.size())));
            for (int i = 0; i < recent.size(); i++) {
                final int idx = i;
                col.addView(songRow(recent.get(i), 0,
                        () -> playFromList(recent, idx, I18n.t("recently_played"), true)));
            }
        }
        // Mix buat kamu: seed dari favorit/paling sering/riwayat, judul
        // menyebut seed, seed tidak ikut tampil, urutan radio apa adanya.
        List<Store.Song> pool = new ArrayList<Store.Song>();
        pool.addAll(store.favorites);
        List<Map.Entry<String, Integer>> topPlayed =
                new ArrayList<Map.Entry<String, Integer>>(store.playCounts.entrySet());
        Collections.sort(topPlayed, (a, b) -> b.getValue() - a.getValue());
        for (int i = 0; i < Math.min(10, topPlayed.size()); i++) {
            Store.Song s = store.statSongs.get(topPlayed.get(i).getKey());
            if (s != null) pool.add(s);
        }
        pool.addAll(store.history);
        pool.removeIf(s -> s.videoId.isEmpty());
        if (!pool.isEmpty()) {
            final Store.Song mixSeed = pool.get(random.nextInt(Math.min(5, pool.size())));
            final LinearLayout box = Ui.col(this);
            col.addView(box);
            JSONObject payload = new JSONObject();
            try { payload.put("videoId", mixSeed.videoId); } catch (Exception ignored) {}
            Core.callAsync("next", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    List<Store.Song> songs = songsFromQueue(data.optJSONArray("queue"));
                    songs.removeIf(s -> s.videoId.equals(mixSeed.videoId));
                    if (songs.size() > 12) songs = new ArrayList<Store.Song>(songs.subList(0, 12));
                    if (songs.isEmpty()) return;
                    String title = fmt("mix_based_fmt", mixSeed.title);
                    box.addView(sectionTitle(title));
                    box.addView(shelfSongs(songs, songs, title));
                }
                @Override public void onError(String err) {}
            });
        }
        // Putar lagi (riwayat 7-16)
        if (store.history.size() > 6) {
            List<Store.Song> again = new ArrayList<Store.Song>(store.history.subList(
                    6, Math.min(16, store.history.size())));
            col.addView(sectionTitle(I18n.t("play_again")));
            col.addView(shelfSongs(again, again, I18n.t("play_again")));
        }
        // Lagu disukai (12)
        if (!store.favorites.isEmpty()) {
            List<Store.Song> favs = new ArrayList<Store.Song>(
                    store.favorites.subList(0, Math.min(12, store.favorites.size())));
            col.addView(sectionTitle(I18n.t("liked_songs_shelf")));
            col.addView(shelfSongs(favs, favs, I18n.t("liked_songs")));
        }
        // Playlist kamu
        if (!store.playlists.isEmpty()) {
            col.addView(sectionTitle(I18n.t("your_playlists")));
            List<View> cards = new ArrayList<View>();
            for (final Store.Playlist p : store.playlists) cards.add(playlistCard(p));
            col.addView(shelf(cards));
        }
        // Tersimpan
        if (!store.saved.isEmpty()) {
            col.addView(sectionTitle(I18n.t("saved")));
            List<View> cards = new ArrayList<View>();
            for (Store.SavedItem it : store.saved) cards.add(savedCard(it));
            col.addView(shelf(cards));
        }
    }

    private View playlistCard(final Store.Playlist p) {
        LinearLayout card = Ui.col(this);
        // .card web: tanpa latar (hover saja), radius-lg, padding mobile 10
        card.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        String thumb = p.tracks.isEmpty() ? "" : p.tracks.get(0).coverUrl();
        Ui.Cover cover = Ui.cover(this, thumb, 136, false);
        cover.setRadiusDp(8);
        cover.setElevation(Ui.dp(this, 8)); // .card .art shadow --shadow
        card.addView(cover, Ui.lp(Ui.dp(this, 136), Ui.dp(this, 136)));
        card.addView(Ui.ellipsize(Ui.text(this, p.name, 15, Ui.TEXT, true), 1),
                Ui.lpM(Ui.dp(this, 136), ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));
        card.addView(Ui.text(this, p.tracks.size() + I18n.t("songs_count_suffix"), 13, Ui.MUTED, false),
                Ui.lpM(Ui.dp(this, 136), ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 5), 0, 0));
        card.setOnClickListener(v -> openLocalPlaylist(p));
        return card;
    }

    private View savedCard(Store.SavedItem it) {
        JSONObject item = new JSONObject();
        try {
            item.put("type", it.type.isEmpty() ? "playlist" : it.type);
            item.put("browseId", it.browseId); item.put("params", it.params);
            item.put("title", it.title); item.put("subtitle", it.subtitle);
            item.put("thumbnail", it.thumbnail);
        } catch (Exception ignored) {}
        return itemCard(item);
    }

    private List<Store.Song> songsFromQueue(JSONArray arr) {
        List<Store.Song> out = new ArrayList<Store.Song>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Store.Song s = Store.Song.fromRow(o);
            if (!s.videoId.isEmpty()) out.add(s);
        }
        return out;
    }

    // ================= Cari =================
    private View buildSearch() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, "search");
        TextView title = Ui.heading(this, I18n.t("search"), 28, Ui.TEXT, -0.045f);
        col.addView(title, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 14)));

        LinearLayout bar = Ui.row(this);
        bar.setBackground(Ui.round(Ui.ELEVATED, 999, this));
        bar.setPadding(Ui.dp(this, 18), Ui.dp(this, 6), Ui.dp(this, 10), Ui.dp(this, 6));
        bar.addView(Ui.icon(this, "search", 20, Ui.MUTED));
        final EditText input = new EditText(this);
        input.setHint(I18n.t("search_hint"));
        input.setHintTextColor(Ui.MUTED);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(16);
        input.setTypeface(Ui.font(this, 400));
        input.setLetterSpacing(-0.01f);
        input.setSingleLine(true);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setText(searchQuery);
        input.setSelection(input.getText().length());
        LinearLayout.LayoutParams ip = Ui.lp(0, Ui.dp(this, 44));
        ip.weight = 1;
        ip.leftMargin = Ui.dp(this, 12);
        bar.addView(input, ip);
        final FrameLayout clearBtn = Ui.iconButton(this, "x", 16, Ui.MUTED, v -> {
            input.setText("");
        });
        clearBtn.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
        bar.addView(clearBtn);
        col.addView(bar);

        final LinearLayout body = Ui.col(this);
        col.addView(body);

        final Runnable[] suggestTask = new Runnable[1];
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                final String q = s.toString().trim();
                clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
                if (suggestTask[0] != null) handler.removeCallbacks(suggestTask[0]);
                if (q.isEmpty()) {
                    searchQuery = "";
                    searchData = null;
                    renderSearchHome(body, input);
                    return;
                }
                suggestTask[0] = () -> fetchSuggest(q, body, input);
                handler.postDelayed(suggestTask[0], 300);
            }
        });
        input.setOnEditorActionListener((v, actionId, event) -> {
            String q = input.getText().toString().trim();
            if (!q.isEmpty()) doSearch(q, body);
            return true;
        });

        if (searchData != null && !searchQuery.isEmpty()) {
            renderSearchResults(body);
        } else if (!searchQuery.isEmpty()) {
            doSearch(searchQuery, body);
        } else {
            renderSearchHome(body, input);
        }
        return scroll;
    }

    private void renderSearchHome(final LinearLayout body, final EditText input) {
        body.removeAllViews();
        if (!store.searchRecents.isEmpty()) {
            LinearLayout head = Ui.row(this);
            TextView ht = sectionTitle(I18n.t("recent_searches"));
            LinearLayout.LayoutParams hp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.weight = 1;
            head.addView(ht, hp);
            TextView clearAll = Ui.text(this, I18n.t("clear"), 13, Ui.ACCENT, true);
            clearAll.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            clearAll.setOnClickListener(v -> {
                store.clearSearchRecents();
                renderSearchHome(body, input);
            });
            head.addView(clearAll);
            body.addView(head);
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = Ui.row(this);
            for (final String q : new ArrayList<String>(store.searchRecents)) {
                LinearLayout chipBox = Ui.row(this);
                chipBox.setBackground(Ui.round(Ui.HOVER_STRONG, 999, this));
                chipBox.setPadding(Ui.dp(this, 14), 0, 0, 0);
                chipBox.setMinimumHeight(Ui.dp(this, 40));
                chipBox.addView(Ui.icon(this, "clock", 15, Ui.MUTED));
                TextView chipText = Ui.textW(this, q, 13.5f, Ui.TEXT, 600);
                chipText.setPadding(Ui.dp(this, 8), Ui.dp(this, 9), Ui.dp(this, 6), Ui.dp(this, 9));
                chipText.setOnClickListener(v -> {
                    input.setText(q);
                    doSearch(q, body);
                });
                chipBox.addView(chipText);
                FrameLayout xBtn = new FrameLayout(this);
                xBtn.setLayoutParams(Ui.lp(Ui.dp(this, 40), Ui.dp(this, 40)));
                Ui.Icon xIcon = Ui.icon(this, "x", 16, Ui.MUTED);
                xBtn.addView(xIcon, new FrameLayout.LayoutParams(
                        Ui.dp(this, 16), Ui.dp(this, 16), Gravity.CENTER));
                xBtn.setOnClickListener(v -> {
                    store.removeSearchRecent(q);
                    renderSearchHome(body, input);
                });
                chipBox.addView(xBtn);
                LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                cp.rightMargin = Ui.dp(this, 10);
                row.addView(chipBox, cp);
            }
            hs.addView(row);
            body.addView(hs);
        }
        // Baru diputar: 6 lagu di atas mood (ala web).
        if (!store.history.isEmpty()) {
            body.addView(sectionTitle(I18n.t("recently_played")));
            final List<Store.Song> recent = new ArrayList<Store.Song>(
                    store.history.subList(0, Math.min(6, store.history.size())));
            for (int i = 0; i < recent.size(); i++) {
                final int idx = i;
                body.addView(songRow(recent.get(i), 0,
                        () -> playFromList(recent, idx, I18n.t("recently_played"), true)));
            }
        }
        body.addView(sectionTitle(I18n.t("browse_all")));
        final LinearLayout grid = Ui.col(this);
        body.addView(grid);
        if (moodsData != null) {
            renderMoods(grid, moodsData.optJSONArray("categories"));
        } else {
            grid.addView(loadingView());
            Core.callAsync("moods", new JSONObject(), new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    moodsData = data;
                    grid.removeAllViews();
                    renderMoods(grid, data.optJSONArray("categories"));
                }
                @Override public void onError(String err) {
                    grid.removeAllViews();
                    grid.addView(emptyView("search", I18n.t("empty_moods_title"),
                            I18n.t("check_connection"), I18n.t("retry"),
                            () -> showTab("search")));
                }
            });
        }
    }

    private void renderMoods(LinearLayout grid, JSONArray categories) {
        if (categories == null) return;
        LinearLayout row = null;
        for (int i = 0; i < categories.length(); i++) {
            final JSONObject cat = categories.optJSONObject(i);
            if (cat == null) continue;
            if (i % 2 == 0) {
                row = Ui.row(this);
                grid.addView(row, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 12)));
            }
            int color = parseColor(cat.optString("color"), Ui.tintFrom(cat.optString("title"), 255));
            // .mood-card: bg var(--mc) solid, radius 8, ::after "♪" 64px
            // opacity .28 rotate(22deg) di kanan bawah (overflow hidden).
            FrameLayout tile = new FrameLayout(this);
            tile.setBackground(Ui.round(color, Ui.RADIUS, this));
            tile.setClipToOutline(true);
            TextView note = Ui.textW(this, "\u266A", 64, Ui.alpha(Color.WHITE, 0.28f), 800);
            note.setRotation(22f);
            FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.END);
            np.rightMargin = Ui.dp(this, -6);
            np.bottomMargin = Ui.dp(this, -18);
            tile.addView(note, np);
            TextView label = Ui.heading(this, cat.optString("title"), 15, Color.WHITE, -0.02f);
            label.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
            tile.addView(label, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            tile.setOnClickListener(v -> openCatalogDetail(
                    cat.optString("browseId"), cat.optString("params"), cat));
            LinearLayout.LayoutParams p = Ui.lp(0, Ui.dp(this, 84)); // aspect-ratio 2/1 di kolom ~168
            p.weight = 1;
            if (i % 2 == 0) p.rightMargin = Ui.dp(this, 12);
            row.addView(tile, p);
        }
    }

    private int parseColor(String hex, int fallback) {
        if (hex == null || hex.isEmpty()) return fallback;
        try { return Color.parseColor(hex.startsWith("#") ? hex : "#" + hex); }
        catch (Exception e) { return fallback; }
    }

    private void fetchSuggest(final String q, final LinearLayout body, final EditText input) {
        JSONObject payload = new JSONObject();
        try { payload.put("q", q); } catch (Exception ignored) {}
        Core.callAsync("suggest", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                if (!q.equals(input.getText().toString().trim())) return;
                JSONArray suggestions = data.optJSONArray("suggestions");
                body.removeAllViews();
                if (suggestions == null) return;
                int max = Math.min(suggestions.length(), 6);
                for (int i = 0; i < max; i++) {
                    final String s = suggestions.optString(i);
                    if (s.isEmpty()) continue;
                    LinearLayout row = Ui.row(this2());
                    row.setPadding(Ui.dp(this2(), 18), Ui.dp(this2(), 10),
                            Ui.dp(this2(), 18), Ui.dp(this2(), 10));
                    TextView t = Ui.ellipsize(Ui.textW(this2(), s, 14, Ui.MUTED, 500), 1);
                    LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tp.weight = 1;
                    tp.leftMargin = Ui.dp(this2(), 0);
                    row.addView(t, tp);
                    row.setOnClickListener(v -> {
                        input.setText(s);
                        doSearch(s, body);
                    });
                    body.addView(row);
                }
            }
            @Override public void onError(String err) {}
        });
    }

    private Context this2() { return this; }

    private void doSearch(final String q, final LinearLayout body) {
        searchQuery = q;
        store.addSearchRecent(q);
        body.removeAllViews();
        body.addView(loadingView());
        JSONObject payload = new JSONObject();
        try {
            payload.put("q", q);
            if (!"all".equals(searchFilter)) payload.put("filter", searchFilter);
        } catch (Exception ignored) {}
        Core.callAsync("search", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                searchData = data;
                renderSearchResults(body);
            }
            @Override public void onError(String err) {
                body.removeAllViews();
                body.addView(emptyView("search", I18n.t("search_failed"),
                        err == null || err.isEmpty() ? I18n.t("try_again_moment") : err,
                        I18n.t("retry"), () -> doSearch(q, body)));
            }
        });
    }

    private void renderSearchResults(final LinearLayout body) {
        body.removeAllViews();
        // Chip filter
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = Ui.row(this);
        String[][] filters = {
                {"all", I18n.t("all")}, {"songs", I18n.t("songs")}, {"videos", I18n.t("videos")},
                {"albums", I18n.t("albums")}, {"artists", I18n.t("artists")},
                {"playlists", I18n.t("playlists")}};
        for (final String[] f : filters) {
            TextView chip = Ui.chip(this, f[1], f[0].equals(searchFilter), v -> {
                searchFilter = f[0];
                doSearch(searchQuery, body);
            });
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Ui.dp(this, 8);
            chips.addView(chip, p);
        }
        hs.addView(chips);
        body.addView(hs, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, Ui.dp(this, 22)));

        JSONArray sections = searchData == null ? null : searchData.optJSONArray("sections");
        if (sections == null || sections.length() == 0) {
            body.addView(emptyView("search", I18n.t("empty_search_title"),
                    I18n.t("empty_search_sub"), null, null));
            return;
        }
        boolean anyRendered = false;
        for (int i = 0; i < sections.length(); i++) {
            JSONObject section = sections.optJSONObject(i);
            if (section == null) continue;
            JSONArray items = section.optJSONArray("items");
            if (items == null || items.length() == 0) continue;
            anyRendered = true;
            String title = section.optString("title");
            boolean top = i == 0 && (title.toLowerCase(Locale.US).contains("top")
                    || title.toLowerCase(Locale.US).contains("teratas"));
            if (top) {
                body.addView(sectionTitle(I18n.t("top_result")));
                JSONObject first = items.optJSONObject(0);
                if (first != null) body.addView(topResultCard(first));
                for (int j = 1; j < Math.min(items.length(), 50); j++) {
                    JSONObject item = items.optJSONObject(j);
                    if (item != null) body.addView(itemRow(item));
                }
            } else if (section.optBoolean("list")) {
                addSection(body, section);
            } else {
                // Grup non-list: baris bila mayoritas lagu, kartu bila bukan.
                boolean mostlySongs = true;
                for (int j = 0; j < items.length(); j++) {
                    JSONObject item = items.optJSONObject(j);
                    if (item != null && !isPlayable(item)) { mostlySongs = false; break; }
                }
                if (!title.isEmpty()) body.addView(sectionTitle(title));
                if (mostlySongs) {
                    for (int j = 0; j < Math.min(items.length(), 50); j++) {
                        JSONObject item = items.optJSONObject(j);
                        if (item != null) body.addView(itemRow(item));
                    }
                } else {
                    body.addView(shelfItems(items));
                }
            }
        }
        if (!anyRendered) {
            body.addView(emptyView("search", I18n.t("empty_search_title"),
                    I18n.t("empty_search_sub"), null, null));
        }
    }

    private View topResultCard(final JSONObject item) {
        // .sr-top mobile: row, gap14, padding12, cover92 radius8, judul20
        LinearLayout card = Ui.row(this);
        card.setBackground(Ui.round(Ui.CARD, Ui.RADIUS_LG, this));
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        boolean artist = "artist".equals(item.optString("type"));
        Ui.Cover cover = Ui.cover(this, item.optString("thumbnail"), 92, artist);
        cover.setRadiusDp(8);
        cover.setElevation(Ui.dp(this, 8));
        card.addView(cover, Ui.lp(Ui.dp(this, 92), Ui.dp(this, 92)));
        LinearLayout meta = Ui.col(this);
        meta.addView(Ui.ellipsize(Ui.heading(this, item.optString("title"), 20, Ui.TEXT, -0.03f), 2));
        String sub = item.optString("subtitle");
        if (sub.isEmpty()) sub = songOf(item).artist;
        if (!sub.isEmpty()) {
            meta.addView(Ui.ellipsize(Ui.textW(this, sub, 13.5f, Ui.MUTED, 500), 1),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        }
        LinearLayout.LayoutParams mp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.weight = 1;
        mp.leftMargin = Ui.dp(this, 14);
        card.addView(meta, mp);
        card.setOnClickListener(v -> onItemClick(item));
        return card;
    }

    // ================= Tangga Lagu =================
    private View buildCharts() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, "charts");
        SimpleDateFormat df = new SimpleDateFormat("EEEE, d MMMM",
                "en".equals(I18n.lang) ? Locale.US : new Locale("id", "ID"));
        col.addView(Ui.text(this, df.format(new Date()), 13, Ui.MUTED, false));
        col.addView(Ui.heading(this, I18n.t("charts"), 28, Ui.TEXT, -0.045f),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, 0));
        final LinearLayout body = Ui.col(this);
        col.addView(body);
        if (chartsData != null) {
            renderCharts(body);
        } else {
            body.addView(loadingView());
            Core.callAsync("charts", new JSONObject(), new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    chartsData = data;
                    body.removeAllViews();
                    renderCharts(body);
                }
                @Override public void onError(String err) {
                    body.removeAllViews();
                    body.addView(emptyView("chart", I18n.t("empty_charts_title"),
                            err == null || err.isEmpty() ? I18n.t("try_again_moment") : err,
                            I18n.t("retry"), () -> { chartsData = null; showTab("charts"); }));
                }
            });
        }
        return scroll;
    }

    private void renderCharts(LinearLayout body) {
        JSONArray sections = chartsData == null ? null : chartsData.optJSONArray("sections");
        boolean any = false;
        if (sections != null) {
            for (int i = 0; i < sections.length(); i++) {
                JSONObject sec = sections.optJSONObject(i);
                JSONArray items = sec == null ? null : sec.optJSONArray("items");
                if (items != null && items.length() > 0) { any = true; break; }
            }
        }
        if (!any) {
            body.addView(emptyView("chart", I18n.t("empty_charts_title"),
                    I18n.t("try_again_moment"), I18n.t("retry"),
                    () -> { chartsData = null; showTab("charts"); }));
            return;
        }
        addSections(body, sections);
    }

    // ================= Detail =================
    private void openCatalogDetail(String browseId, String params, JSONObject seedItem) {
        openCatalogDetail(browseId, params, seedItem, true);
    }

    private void openCatalogDetail(final String browseId, final String params,
                                   final JSONObject seedItem, final boolean push) {
        if (browseId == null || browseId.isEmpty()) return;
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, browseId);
        col.addView(backBar(seedItem == null ? "" : seedItem.optString("title")));
        final LinearLayout body = Ui.col(this);
        col.addView(body);
        body.addView(loadingView());
        setContent(scroll, push);
        JSONObject payload = new JSONObject();
        try {
            payload.put("id", browseId);
            if (params != null && !params.isEmpty()) payload.put("params", params);
        } catch (Exception ignored) {}
        Core.callAsync("browse", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                body.removeAllViews();
                renderCatalogDetail(body, browseId, params, seedItem, data);
            }
            @Override public void onError(String err) {
                body.removeAllViews();
                body.addView(errorView(err, () ->
                        openCatalogDetail(browseId, params, seedItem, false)));
            }
        });
    }

    private View backBar(String title) {
        LinearLayout row = Ui.row(this);
        // #topbar: linear-gradient(180deg, main-bg 72%, transparent)
        row.setBackground(Ui.topbarGradient(this));
        FrameLayout back = Ui.iconButton(this, "chevron_left", 18,
                Ui.dark ? Color.WHITE : Ui.TEXT, v -> onBackPressed());
        back.setBackground(Ui.round(Ui.dark ? 0x8C000000 : 0x14000000, 999, this)); // .tb-btn
        row.addView(back);
        TextView t = Ui.ellipsize(Ui.text(this, title == null ? "" : title, 16, Ui.TEXT, true), 1);
        LinearLayout.LayoutParams p = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.weight = 1;
        row.addView(t, p);
        return row;
    }

    private void renderCatalogDetail(LinearLayout body, final String browseId, final String params,
                                     JSONObject seedItem, JSONObject data) {
        JSONObject header = data.optJSONObject("header");
        if (header == null) header = new JSONObject();
        String type = seedItem == null ? "" : seedItem.optString("type");
        String title = header.optString("title");
        if (title.isEmpty() && seedItem != null) title = seedItem.optString("title");
        String thumb = header.optString("thumbnail");
        if (thumb.isEmpty() && seedItem != null) thumb = seedItem.optString("thumbnail");
        boolean artist = "artist".equals(type) || browseId.startsWith("UC");
        final List<Store.Song> tracks = songsFromQueue(data.optJSONArray("tracks"));
        final String fTitle = title;

        body.addView(detailHeader(browseId, thumb, artist,
                kickerFor(type, browseId), title,
                firstNonEmpty(header.optString("subtitle"), header.optString("strapline")),
                header.optString("description")));
        // Aksi
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER);
        if (!tracks.isEmpty()) {
            actions.addView(playCircle(() -> playFromList(tracks, 0, fTitle, true)));
            TextView shuffleBtn = Ui.pill(this, I18n.t("shuffle"), false, v -> {
                store.shuffle = true;
                store.save();
                toast(I18n.t("shuffle_on"));
                playFromList(tracks, random.nextInt(tracks.size()), fTitle, true);
            });
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = Ui.dp(this, 16);
            actions.addView(shuffleBtn, sp);
        }
        final Store.SavedItem savedItem = new Store.SavedItem();
        savedItem.browseId = browseId;
        savedItem.type = type.isEmpty() ? "playlist" : type;
        savedItem.title = title;
        savedItem.subtitle = header.optString("subtitle");
        savedItem.thumbnail = thumb;
        savedItem.params = params == null ? "" : params;
        final TextView saveBtn = Ui.pill(this,
                store.isSaved(browseId) ? I18n.t("saved") : I18n.t("save"), false, null);
        saveBtn.setOnClickListener(v -> {
            boolean now = store.toggleSaved(savedItem);
            saveBtn.setText(now ? I18n.t("saved") : I18n.t("save"));
            toast(now ? I18n.t("saved_toast") : I18n.t("removed_toast"));
        });
        LinearLayout.LayoutParams svp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        svp.leftMargin = Ui.dp(this, 16);
        actions.addView(saveBtn, svp);
        body.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 10)));

        for (int i = 0; i < tracks.size(); i++) {
            final int idx = i;
            body.addView(songRow(tracks.get(i), i + 1,
                    () -> playFromList(tracks, idx, fTitle, true)));
        }
        JSONArray detailSections = data.optJSONArray("sections");
        boolean hasSections = false;
        if (detailSections != null) {
            for (int i = 0; i < detailSections.length(); i++) {
                JSONObject sec = detailSections.optJSONObject(i);
                JSONArray items = sec == null ? null : sec.optJSONArray("items");
                if (items != null && items.length() > 0) { hasSections = true; break; }
            }
        }
        if (tracks.isEmpty() && !hasSections) {
            body.addView(emptyView("note", I18n.t("empty_detail_title"),
                    I18n.t("empty_detail_sub"), I18n.t("go_home"),
                    () -> showTab("home")));
        } else {
            addSections(body, detailSections);
        }
    }

    private String kickerFor(String type, String browseId) {
        if ("album".equals(type)) return I18n.t("albums");
        if ("artist".equals(type) || browseId.startsWith("UC")) return I18n.t("artists");
        if ("playlist".equals(type) || browseId.startsWith("VL") || browseId.startsWith("PL"))
            return I18n.t("playlists");
        return "";
    }

    private String firstNonEmpty(String a, String b) {
        return a != null && !a.isEmpty() ? a : (b == null ? "" : b);
    }

    private View detailHeader(String seed, String thumb, boolean circle, String kicker,
                              String title, String subtitle, String description) {
        LinearLayout col = Ui.col(this);
        // .detail-head: fade ke main-bg di atas hsl(--tint,40%,32%)
        // -> hsl(--tint,18%,14%) (terang 50/78 -> 30/92), margin -16 sisi.
        col.setBackground(Ui.detailGradient(this, seed));
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 48), Ui.dp(this, 16), Ui.dp(this, 20));
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        hp.leftMargin = Ui.dp(this, -16);
        hp.rightMargin = Ui.dp(this, -16);
        hp.bottomMargin = Ui.dp(this, 8);
        col.setLayoutParams(hp);
        if (thumb == null || thumb.isEmpty()) {
            // .detail-ph: 135deg #450af5, accent 55%, #c4efd9 + ikon note
            FrameLayout ph = new FrameLayout(this);
            ph.setBackground(Ui.detailPhGradient(8, this));
            ph.setElevation(Ui.dp(this, 16));
            ph.addView(Ui.icon(this, "note", 72, Color.WHITE),
                    new FrameLayout.LayoutParams(Ui.dp(this, 72), Ui.dp(this, 72),
                            Gravity.CENTER));
            LinearLayout.LayoutParams pp = Ui.lp(Ui.dp(this, 150), Ui.dp(this, 150));
            pp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(ph, pp);
        } else {
            Ui.Cover cover = Ui.cover(this, thumb, 150, circle);
            cover.setRadiusDp(8);
            cover.setElevation(Ui.dp(this, 16)); // 0 8px 40px rgba(0,0,0,.55)
            LinearLayout.LayoutParams cp = Ui.lp(Ui.dp(this, 150), Ui.dp(this, 150));
            cp.gravity = Gravity.CENTER_HORIZONTAL;
            col.addView(cover, cp);
        }
        if (kicker != null && !kicker.isEmpty()) {
            TextView k = Ui.heading(this, kicker.toUpperCase(Locale.US), 12, Ui.MUTED, 0.08f);
            k.setGravity(Gravity.CENTER);
            col.addView(k, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
        }
        TextView t = Ui.heading(this, title, 32, Ui.TEXT, -0.045f);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = Ui.textW(this, subtitle, 14, Ui.MUTED, 500);
            s.setGravity(Gravity.CENTER);
            col.addView(s, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        }
        if (description != null && !description.isEmpty()) {
            TextView d = Ui.ellipsize(Ui.text(this, description, 13, Ui.MUTED, false), 4);
            d.setGravity(Gravity.CENTER);
            col.addView(d, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        }
        return col;
    }

    private View playCircle(final Runnable click) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(Ui.round(Ui.ACCENT, 999, this));
        f.setLayoutParams(Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48))); // .play-main mobile 48
        f.setElevation(Ui.dp(this, 8));
        Ui.Icon icon = Ui.icon(this, "play", 20, Ui.ON_ACCENT);
        FrameLayout.LayoutParams ip = new FrameLayout.LayoutParams(
                Ui.dp(this, 20), Ui.dp(this, 20), Gravity.CENTER);
        ip.leftMargin = Ui.dp(this, 2); // optical centering
        f.addView(icon, ip);
        f.setOnClickListener(v -> click.run());
        return f;
    }

    private void openLocalPlaylist(final Store.Playlist playlist) {
        openLocalDetail(playlist.name, playlist.tracks, playlist, false);
    }

    private void openLikedSongs() {
        openLocalDetail(I18n.t("liked_songs"), store.favorites, null, true);
    }

    private void openLocalDetail(String title, List<Store.Song> tracks,
                                 Store.Playlist playlist, boolean liked) {
        openLocalDetail(title, tracks, playlist, liked, true);
    }

    private void openLocalDetail(final String title, final List<Store.Song> tracks,
                                 final Store.Playlist playlist, final boolean liked,
                                 final boolean push) {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, liked ? "library" : (playlist == null ? title : playlist.id));
        col.addView(backBar(title));
        String thumb = tracks.isEmpty() ? "" : tracks.get(0).coverUrl();
        LinearLayout header = Ui.col(this);
        if (liked) {
            // Web: .detail-head gradient tint + .detail-ph.liked
            // (--liked-grad) sebagai cover-nya.
            header.setBackground(Ui.detailGradient(this, "liked"));
            header.setPadding(Ui.dp(this, 16), Ui.dp(this, 48), Ui.dp(this, 16), Ui.dp(this, 20));
            header.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams hp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            hp.leftMargin = Ui.dp(this, -16);
            hp.rightMargin = Ui.dp(this, -16);
            hp.bottomMargin = Ui.dp(this, 8);
            header.setLayoutParams(hp);
            FrameLayout heartBox = new FrameLayout(this);
            heartBox.setBackground(Ui.likedGradient(8, this));
            heartBox.setElevation(Ui.dp(this, 16));
            LinearLayout.LayoutParams hb = Ui.lp(Ui.dp(this, 150), Ui.dp(this, 150));
            hb.gravity = Gravity.CENTER_HORIZONTAL;
            heartBox.setLayoutParams(hb);
            Ui.Icon heart = Ui.icon(this, "heart_fill", 72, Color.WHITE);
            heartBox.addView(heart, new FrameLayout.LayoutParams(
                    Ui.dp(this, 72), Ui.dp(this, 72), Gravity.CENTER));
            header.addView(heartBox);
            TextView t = Ui.heading(this, title, 32, Ui.TEXT, -0.045f);
            t.setGravity(Gravity.CENTER);
            header.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, 0));
            TextView s = Ui.text(this, tracks.size() + I18n.t("songs_count_suffix"),
                    14, Ui.MUTED, false);
            s.setGravity(Gravity.CENTER);
            header.addView(s, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
            col.addView(header);
        } else {
            col.addView(detailHeader(playlist == null ? title : playlist.id, thumb, false,
                    I18n.t("playlists"), title,
                    tracks.size() + I18n.t("songs_count_suffix")
                            + " · " + I18n.t("local_playlist"), ""));
        }
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER);
        if (!tracks.isEmpty()) {
            final List<Store.Song> snapshot = new ArrayList<Store.Song>(tracks);
            actions.addView(playCircle(() -> playFromList(snapshot, 0, title, true)));
            TextView shuffleBtn = Ui.pill(this, I18n.t("shuffle"), false, v -> {
                store.shuffle = true;
                store.save();
                toast(I18n.t("shuffle_on"));
                playFromList(snapshot, random.nextInt(snapshot.size()), title, true);
            });
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = Ui.dp(this, 16);
            actions.addView(shuffleBtn, sp);
        }
        if (playlist != null) {
            TextView rename = Ui.pill(this, I18n.t("rename"), false,
                    v -> showRenamePlaylist(playlist, () ->
                            openLocalDetail(playlist.name, playlist.tracks, playlist, false, false)));
            LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = Ui.dp(this, 16);
            actions.addView(rename, rp);
            TextView delete = Ui.pill(this, I18n.t("delete"), false,
                    v -> confirmDialog(fmt("delete_playlist_fmt", playlist.name), () -> {
                        store.deletePlaylist(playlist);
                        toast(I18n.t("playlist_deleted"));
                        showTab("library");
                    }));
            LinearLayout.LayoutParams dp2 = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dp2.leftMargin = Ui.dp(this, 16);
            actions.addView(delete, dp2);
        }
        col.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 10)));
        if (tracks.isEmpty()) {
            if (liked) {
                col.addView(emptyView("heart", I18n.t("empty_liked_title"),
                        I18n.t("empty_liked_sub"), I18n.t("find_songs"),
                        () -> showTab("search")));
            } else {
                col.addView(emptyView("note", I18n.t("empty_playlist_title"),
                        I18n.t("empty_playlist_sub"), I18n.t("find_songs"),
                        () -> showTab("search")));
            }
        } else {
            final List<Store.Song> snapshot = new ArrayList<Store.Song>(tracks);
            for (int i = 0; i < snapshot.size(); i++) {
                final int idx = i;
                final Store.Song song = snapshot.get(i);
                if (playlist != null) {
                    col.addView(songRowMenu(song, i + 1,
                            () -> playFromList(snapshot, idx, title, true),
                            () -> showSongMenuInPlaylist(song, playlist, idx,
                                    () -> openLocalDetail(playlist.name, playlist.tracks,
                                            playlist, false, false))));
                } else {
                    col.addView(songRow(song, i + 1,
                            () -> playFromList(snapshot, idx, title, true)));
                }
            }
        }
        setContent(scroll, push);
    }

    // ================= Library =================
    private View buildLibrary() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, "library");
        col.addView(Ui.heading(this, I18n.t("library_title"), 28, Ui.TEXT, -0.045f),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 22)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = Ui.row(this);
        String[][] tabs = {
                {"playlists", I18n.t("playlists")}, {"favorites", I18n.t("favorites")},
                {"saved", I18n.t("saved")}, {"downloads", I18n.t("downloads")},
                {"history", I18n.t("history")}, {"stats", I18n.t("stats")}};
        for (final String[] t : tabs) {
            TextView chip = Ui.chip(this, t[1], t[0].equals(libraryTab), v -> {
                libraryTab = t[0];
                showTab("library");
            });
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Ui.dp(this, 8);
            chips.addView(chip, p);
        }
        hs.addView(chips);
        col.addView(hs, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 22)));

        if ("playlists".equals(libraryTab)) buildLibraryPlaylists(col);
        else if ("favorites".equals(libraryTab)) buildSongListTab(col, store.favorites, I18n.t("liked_songs"), "favorites");
        else if ("history".equals(libraryTab)) buildSongListTab(col, store.history, I18n.t("history"), "history");
        else if ("saved".equals(libraryTab)) buildSavedTab(col);
        else if ("downloads".equals(libraryTab)) buildDownloadsTab(col);
        else buildStatsTab(col);
        return scroll;
    }

    private void buildLibraryPlaylists(LinearLayout col) {
        LinearLayout actions1 = Ui.row(this);
        TextView newBtn = Ui.pill(this, I18n.t("new_playlist"), true, v -> showNewPlaylist(null));
        newBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        actions1.addView(newBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) newBtn.getLayoutParams()).weight = 1;
        TextView importBtn = Ui.pill(this, I18n.t("import_link"), false, v -> showImportDialog());
        LinearLayout.LayoutParams ip = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.weight = 1;
        ip.leftMargin = Ui.dp(this, 8);
        importBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        actions1.addView(importBtn, ip);
        col.addView(actions1, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        LinearLayout actions2 = Ui.row(this);
        TextView backupBtn = Ui.pill(this, I18n.t("backup"), false, v -> startBackup());
        actions2.addView(backupBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) backupBtn.getLayoutParams()).weight = 1;
        TextView restoreBtn = Ui.pill(this, I18n.t("restore"), false, v -> startRestore());
        LinearLayout.LayoutParams rp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.weight = 1;
        rp.leftMargin = Ui.dp(this, 8);
        backupBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        restoreBtn.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        actions2.addView(restoreBtn, rp);
        col.addView(actions2, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, Ui.dp(this, 22)));

        // Kartu Lagu Disukai gradien ungu
        LinearLayout liked = Ui.row(this);
        liked.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        FrameLayout likedCover = new FrameLayout(this);
        likedCover.setBackground(Ui.likedGradient(4, this)); // .lib-ph.liked-ph
        likedCover.setLayoutParams(Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        likedCover.addView(Ui.icon(this, "heart_fill", 22, Color.WHITE),
                new FrameLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER));
        liked.addView(likedCover);
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.textW(this, I18n.t("liked_songs"), 14.5f, Ui.TEXT, 600));
        texts.addView(Ui.text(this, store.favorites.size() + I18n.t("songs_count_suffix"),
                12.5f, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 3), 0, 0));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 12);
        liked.addView(texts, tp);
        liked.setOnClickListener(v -> openLikedSongs());
        col.addView(liked, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, 0));

        if (store.playlists.isEmpty()) {
            col.addView(emptyView("note", I18n.t("no_playlists_yet"),
                    I18n.t("empty_playlists_sub"), null, null));
        }
        for (final Store.Playlist p : store.playlists) {
            LinearLayout row = Ui.row(this);
            row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 2), Ui.dp(this, 8));
            String thumb = p.tracks.isEmpty() ? "" : p.tracks.get(0).coverUrl();
            Ui.Cover cover = Ui.cover(this, thumb, 48, false);
            cover.setRadiusDp(4);
            row.addView(cover, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
            LinearLayout t2 = Ui.col(this);
            t2.addView(Ui.ellipsize(Ui.textW(this, p.name, 14.5f, Ui.TEXT, 600), 1));
            t2.addView(Ui.text(this, p.tracks.size() + I18n.t("songs_count_suffix"),
                    12.5f, Ui.MUTED, false),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
            LinearLayout.LayoutParams tp2 = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp2.weight = 1;
            tp2.leftMargin = Ui.dp(this, 14);
            row.addView(t2, tp2);
            row.addView(Ui.iconButton(this, "more", 18, Ui.MUTED, v -> showPlaylistMenu(p)));
            row.setOnClickListener(v -> openLocalPlaylist(p));
            col.addView(row);
        }
    }

    private void buildSongListTab(LinearLayout col, List<Store.Song> songs,
                                  final String context, String kind) {
        if (songs.isEmpty()) {
            if ("history".equals(kind)) {
                col.addView(emptyView("clock", I18n.t("empty_history_title"),
                        I18n.t("empty_history_sub"), I18n.t("browse_home"),
                        () -> showTab("home")));
            } else {
                col.addView(emptyView("heart", I18n.t("empty_liked_title"),
                        I18n.t("empty_liked_sub"), I18n.t("find_songs"),
                        () -> showTab("search")));
            }
            return;
        }
        final List<Store.Song> snapshot = new ArrayList<Store.Song>(songs);
        LinearLayout actions = Ui.row(this);
        TextView playAll = Ui.pill(this, I18n.t("play_all"), true,
                v -> playFromList(snapshot, 0, context, true));
        actions.addView(playAll, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) playAll.getLayoutParams()).weight = 1;
        TextView shuffleBtn = Ui.pill(this, I18n.t("shuffle"), false, v -> {
            store.shuffle = true;
            store.save();
            toast(I18n.t("shuffle_on"));
            playFromList(snapshot, random.nextInt(snapshot.size()), context, true);
        });
        LinearLayout.LayoutParams sp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.weight = 1;
        sp.leftMargin = Ui.dp(this, 10);
        actions.addView(shuffleBtn, sp);
        col.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, Ui.dp(this, 12)));
        for (int i = 0; i < snapshot.size(); i++) {
            final int idx = i;
            col.addView(songRow(snapshot.get(i), 0,
                    () -> playFromList(snapshot, idx, context, true)));
        }
    }

    private void buildSavedTab(LinearLayout col) {
        if (store.saved.isEmpty()) {
            col.addView(emptyView("bookmark", I18n.t("empty_saved_title"),
                    I18n.t("empty_saved_sub"), I18n.t("browse_moods"),
                    () -> showTab("search")));
            return;
        }
        LinearLayout row = null;
        for (int i = 0; i < store.saved.size(); i++) {
            if (i % 2 == 0) {
                row = Ui.row(this);
                row.setGravity(Gravity.TOP);
                col.addView(row, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));
            }
            View card = savedCard(store.saved.get(i));
            LinearLayout.LayoutParams p = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            p.weight = 1;
            if (i % 2 == 0) p.rightMargin = Ui.dp(this, 6);
            row.addView(card, p);
        }
    }

    // ================= Lagu unduhan =================
    /** Gabungan registry unduhan aplikasi + file audio di
     *  Downloads/Azusa Music (MediaStore), dedupe nama file. Entri
     *  registry yang file-nya sudah hilang tetap tampil dengan tanda,
     *  supaya bisa dibersihkan user. */
    private List<Store.Downloaded> downloadedSongs() {
        Map<String, Store.Downloaded> byName =
                new java.util.LinkedHashMap<String, Store.Downloaded>();
        for (Store.Downloaded d : store.downloaded) byName.put(d.fileName, d);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                String[] proj = {MediaStore.Audio.Media._ID,
                        MediaStore.Audio.Media.DISPLAY_NAME,
                        MediaStore.Audio.Media.TITLE,
                        MediaStore.Audio.Media.ARTIST};
                Cursor c = getContentResolver().query(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, proj,
                        MediaStore.Audio.Media.RELATIVE_PATH + " LIKE ?",
                        new String[]{"Download/Azusa Music/%"},
                        MediaStore.Audio.Media.DATE_ADDED + " DESC");
                if (c != null) {
                    while (c.moveToNext()) {
                        String name = c.getString(1);
                        if (name == null || byName.containsKey(name)) continue;
                        Store.Downloaded d = new Store.Downloaded();
                        d.fileName = name;
                        d.uri = ContentUris.withAppendedId(
                                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                                c.getLong(0)).toString();
                        String title = c.getString(2);
                        String artist = c.getString(3);
                        if (title != null && !title.isEmpty()
                                && !"<unknown>".equals(title)) d.title = title;
                        if (artist != null && !"<unknown>".equals(artist)) {
                            d.artist = artist;
                        }
                        if (d.title.isEmpty()) {
                            // Parse "Artis - Judul.ext" di core Rust.
                            JSONObject payload = new JSONObject();
                            try { payload.put("fileName", name); }
                            catch (Exception ignored) {}
                            JSONObject parsed = null;
                            try {
                                parsed = Core.call("downloadedParse", payload);
                            } catch (Exception ignored) {}
                            if (parsed != null) {
                                d.title = parsed.optString("title");
                                if (d.artist.isEmpty()) {
                                    d.artist = parsed.optString("artist");
                                }
                            }
                        }
                        if (d.title.isEmpty()) d.title = name;
                        byName.put(name, d);
                    }
                    c.close();
                }
            } catch (Exception ignored) {}
        }
        return new ArrayList<Store.Downloaded>(byName.values());
    }

    /** Status unduhan dari DownloadManager: -1 tidak diketahui/selesai. */
    private int downloadStatus(Store.Downloaded d) {
        if (d.downloadId < 0) return -1;
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm == null) return -1;
            Cursor c = dm.query(new DownloadManager.Query()
                    .setFilterById(d.downloadId));
            int status = -1;
            if (c != null) {
                if (c.moveToFirst()) {
                    status = c.getInt(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_STATUS));
                    String local = c.getString(c.getColumnIndexOrThrow(
                            DownloadManager.COLUMN_LOCAL_URI));
                    if (local != null && !local.isEmpty()
                            && !local.equals(d.uri)) {
                        d.uri = local;
                        store.save();
                    }
                }
                c.close();
            }
            return status;
        } catch (Exception e) {
            return -1;
        }
    }

    private boolean downloadedFileExists(Store.Downloaded d) {
        if (d.uri == null || d.uri.isEmpty()) return false;
        try {
            java.io.InputStream in = getContentResolver()
                    .openInputStream(Uri.parse(d.uri));
            if (in == null) return false;
            in.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void buildDownloadsTab(LinearLayout col) {
        final List<Store.Downloaded> items = downloadedSongs();
        if (items.isEmpty()) {
            col.addView(emptyView("download", I18n.t("empty_downloads_title"),
                    I18n.t("empty_downloads_sub"), I18n.t("find_songs"),
                    () -> showTab("search")));
            return;
        }
        // Antrean putar hanya yang file-nya ada.
        final List<Store.Song> playable = new ArrayList<Store.Song>();
        final Map<String, Integer> playableIndex = new HashMap<String, Integer>();
        for (Store.Downloaded d : items) {
            if (downloadedFileExists(d)) {
                playableIndex.put(d.fileName, playable.size());
                playable.add(d.toSong());
            }
        }
        if (!playable.isEmpty()) {
            LinearLayout actions = Ui.row(this);
            TextView playAll = Ui.pill(this, I18n.t("play_all"), true,
                    v -> playFromList(playable, 0,
                            I18n.t("downloaded_songs"), true));
            actions.addView(playAll, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
            ((LinearLayout.LayoutParams) playAll.getLayoutParams()).weight = 1;
            col.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, Ui.dp(this, 12)));
        }
        for (final Store.Downloaded d : items) {
            int status = downloadStatus(d);
            boolean running = status == DownloadManager.STATUS_RUNNING
                    || status == DownloadManager.STATUS_PENDING
                    || status == DownloadManager.STATUS_PAUSED;
            boolean exists = downloadedFileExists(d);
            String sub = d.artist;
            if (running) sub = I18n.t("downloading_file");
            else if (!exists) sub = I18n.t("download_missing");
            final Integer idx = playableIndex.get(d.fileName);
            col.addView(songRowFull(d.toSong(), 0, sub,
                    () -> {
                        if (idx != null) {
                            playFromList(playable, idx,
                                    I18n.t("downloaded_songs"), true);
                        } else {
                            toast(running ? I18n.t("downloading_file")
                                    : I18n.t("download_missing"));
                        }
                    },
                    () -> showDownloadedMenu(d)));
        }
    }

    private void showDownloadedMenu(final Store.Downloaded d) {
        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry(I18n.t("delete_download"), () -> {
            // Hapus file-nya (MediaStore/content uri atau file biasa),
            // lalu entri registry; file yang sudah hilang cukup registry.
            try {
                if (d.uri != null && d.uri.startsWith("content://")) {
                    getContentResolver().delete(Uri.parse(d.uri), null, null);
                } else if (d.uri != null && d.uri.startsWith("file://")) {
                    new java.io.File(Uri.parse(d.uri).getPath()).delete();
                }
            } catch (Exception ignored) {}
            store.removeDownloaded(d);
            toast(I18n.t("download_deleted"));
            showTab("library");
        }));
        showMenuDialog(d.title, entries);
    }

    private void buildStatsTab(LinearLayout col) {
        col.addView(Ui.text(this, I18n.t("stats_subtitle"), 13, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        col.addView(Ui.heading(this, I18n.t("stats_title"), 22, Ui.TEXT, -0.03f),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 2), 0, Ui.dp(this, 4)));
        // 4 kartu angka
        LinearLayout row1 = Ui.row(this);
        row1.addView(statCard(String.valueOf(store.totalPlays), I18n.t("total_plays")), weightLp());
        View c2 = statCard(String.valueOf(Math.round(store.totalMinutes)), I18n.t("minutes_listened"));
        LinearLayout.LayoutParams p2 = weightLp();
        p2.leftMargin = Ui.dp(this, 14);
        row1.addView(c2, p2);
        col.addView(row1, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        // Artis teratas (artis pertama saja, ala web)
        Map<String, Integer> byArtist = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : store.playCounts.entrySet()) {
            Store.Song s = store.statSongs.get(e.getKey());
            String artist = s == null ? "" : s.artist.split(",")[0].trim();
            if (artist.isEmpty()) artist = I18n.t("unknown_artist");
            Integer c = byArtist.get(artist);
            byArtist.put(artist, (c == null ? 0 : c) + e.getValue());
        }
        LinearLayout row2 = Ui.row(this);
        row2.addView(statCard(String.valueOf(store.statSongs.size()), I18n.t("unique_songs")), weightLp());
        View c4 = statCard(String.valueOf(byArtist.size()), I18n.t("artists"));
        LinearLayout.LayoutParams p4 = weightLp();
        p4.leftMargin = Ui.dp(this, 14);
        row2.addView(c4, p4);
        col.addView(row2, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));

        List<Map.Entry<String, Integer>> artistList =
                new ArrayList<Map.Entry<String, Integer>>(byArtist.entrySet());
        Collections.sort(artistList, (a, b) -> b.getValue() - a.getValue());
        if (!artistList.isEmpty()) {
            col.addView(sectionTitle(I18n.t("top_artists")));
            int maxPlays = Math.max(1, artistList.get(0).getValue());
            int max = Math.min(artistList.size(), 10);
            for (int i = 0; i < max; i++) {
                Map.Entry<String, Integer> e = artistList.get(i);
                LinearLayout row = Ui.row(this);
                row.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
                TextView num = Ui.heading(this, String.valueOf(i + 1), 13, Ui.MUTED, 0);
                num.setGravity(Gravity.CENTER);
                row.addView(num, Ui.lp(Ui.dp(this, 22), ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView name = Ui.ellipsize(Ui.textW(this, e.getKey(), 14, Ui.TEXT, 600), 1);
                LinearLayout.LayoutParams np = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                np.weight = 1;
                row.addView(name, np);
                // Bar proporsi terhadap artis teratas.
                FrameLayout track = new FrameLayout(this);
                track.setBackground(Ui.round(Ui.HOVER_STRONG, 5, this)); // .sb-bar h10 r5
                int trackW = Ui.dp(this, 90);
                track.setLayoutParams(Ui.lpM(trackW, Ui.dp(this, 10),
                        Ui.dp(this, 12), 0, Ui.dp(this, 12), 0));
                View fill = new View(this);
                fill.setBackground(Ui.round(Ui.ACCENT, 5, this));
                int fillW = Math.max(Ui.dp(this, 10),
                        Math.round(trackW * (float) e.getValue() / maxPlays));
                track.addView(fill, new FrameLayout.LayoutParams(fillW, Ui.dp(this, 10)));
                row.addView(track);
                TextView cnt = Ui.text(this, String.valueOf(e.getValue()), 12.5f, Ui.MUTED, false);
                cnt.setGravity(Gravity.END);
                row.addView(cnt, Ui.lp(Ui.dp(this, 40), ViewGroup.LayoutParams.WRAP_CONTENT));
                col.addView(row);
            }
        }
        // Paling sering diputar: 20 lagu, subjudul artis · n putaran · m menit
        List<Map.Entry<String, Integer>> songList =
                new ArrayList<Map.Entry<String, Integer>>(store.playCounts.entrySet());
        Collections.sort(songList, (a, b) -> b.getValue() - a.getValue());
        if (!songList.isEmpty()) {
            col.addView(sectionTitle(I18n.t("most_played")));
            final List<Store.Song> top = new ArrayList<Store.Song>();
            final List<Integer> topCounts = new ArrayList<Integer>();
            int max = Math.min(songList.size(), 20);
            for (int i = 0; i < max; i++) {
                Store.Song s = store.statSongs.get(songList.get(i).getKey());
                if (s != null) { top.add(s); topCounts.add(songList.get(i).getValue()); }
            }
            for (int i = 0; i < top.size(); i++) {
                final int idx = i;
                Store.Song s = top.get(i);
                Long secs = store.statSecs.get(s.videoId);
                long mins = secs == null ? 0 : Math.round(secs / 60.0);
                String sub = s.artist + " · " + topCounts.get(i) + " " + I18n.t("plays_suffix")
                        + (mins > 0 ? " · " + mins + " " + I18n.t("minutes") : "");
                col.addView(songRowFull(s, i + 1, sub,
                        () -> playFromList(top, idx, I18n.t("most_played"), true), null));
            }
        }
        if (store.totalPlays == 0) {
            col.addView(emptyView("chart", I18n.t("empty_stats_title"),
                    I18n.t("empty_stats_sub"), I18n.t("browse_home"),
                    () -> showTab("home")));
        }
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams p = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.weight = 1;
        return p;
    }

    private View statCard(String value, String label) {
        LinearLayout card = Ui.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(Ui.roundStroke(Ui.CARD, Ui.alpha(Ui.TEXT, 0.06f), Ui.RADIUS_LG, this));
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20));
        TextView num = Ui.textW(this, value, 32, Ui.ACCENT, 900);
        num.setLetterSpacing(-0.04f);
        num.setGravity(Gravity.CENTER);
        card.addView(num);
        TextView lbl = Ui.textW(this, label, 12.5f, Ui.MUTED, 600);
        lbl.setGravity(Gravity.CENTER);
        card.addView(lbl,
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 4), 0, 0));
        return card;
    }

    // ================= Dialog & menu =================
    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    /** .modal-card web: bg --card-hover (terang #fff), radius16, lebar maks 420,
     *  overlay rgba(0,0,0,.65). Diterapkan ke jendela dialog sistem. */
    private AlertDialog styleDialog(AlertDialog d) {
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(Ui.round(
                    Ui.dark ? Ui.CARD_HOVER : Color.WHITE, 16, this));
            d.getWindow().setDimAmount(0.65f);
            int w = Math.min(Ui.dp(this, 420),
                    getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 32));
            d.getWindow().setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.setOnShowListener(dlg -> {
            if (d.getWindow() != null) {
                Ui.applyFontTree(this, d.getWindow().getDecorView());
            }
            try {
                android.widget.Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
                if (pos != null) pos.setTextColor(Ui.ACCENT);
                android.widget.Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
                if (neg != null) neg.setTextColor(Ui.MUTED);
            } catch (Exception ignored) {}
        });
        try {
            android.widget.Button pos = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (pos != null) pos.setTextColor(Ui.ACCENT);
            android.widget.Button neg = d.getButton(AlertDialog.BUTTON_NEGATIVE);
            if (neg != null) neg.setTextColor(Ui.MUTED);
        } catch (Exception ignored) {}
        return d;
    }

    private void confirmDialog(String message, final Runnable onYes) {
        styleDialog(dialogBuilder()
                .setMessage(message)
                .setPositiveButton(I18n.t("delete"), (d, w) -> onYes.run())
                .setNegativeButton(I18n.t("cancel"), null)
                .create()).show();
    }

    // Menu konteks custom: baris bisa nonaktif (mis. Naikkan di posisi pertama).
    private static class MenuEntry {
        final String label;
        final boolean enabled;
        final Runnable action;
        MenuEntry(String label, Runnable action) { this(label, true, action); }
        MenuEntry(String label, boolean enabled, Runnable action) {
            this.label = label; this.enabled = enabled; this.action = action;
        }
    }

    private void showMenuDialog(String title, List<MenuEntry> entries) {
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 12));
        final AlertDialog[] holder = new AlertDialog[1];
        for (final MenuEntry e : entries) {
            TextView row = Ui.textW(this, e.label, 14.5f, Ui.TEXT, 500);
            row.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));
            row.setMinHeight(Ui.dp(this, Ui.TOUCH));
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (!e.enabled) {
                row.setAlpha(0.35f);
            } else {
                row.setOnClickListener(v -> {
                    if (holder[0] != null) holder[0].dismiss();
                    if (e.action != null) e.action.run();
                });
            }
            wrap.addView(row, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        holder[0] = styleDialog(dialogBuilder().setTitle(title).setView(scroll).create());
        holder[0].show();
    }

    private void goToArtist(Store.Song song) {
        if (song == null) return;
        closeNowPlaying();
        if (!song.artistBrowseId.isEmpty()) {
            JSONObject seed = new JSONObject();
            try {
                seed.put("type", "artist");
                seed.put("title", song.artist);
            } catch (Exception ignored) {}
            openCatalogDetail(song.artistBrowseId, "", seed);
        } else if (!song.artist.isEmpty()) {
            searchQuery = song.artist.split(",")[0].trim();
            searchFilter = "all";
            searchData = null;
            showTab("search");
        }
    }

    private void showNewPlaylist(final Store.Song addAfter) {
        final EditText input = input(I18n.t("my_playlist"), false);
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), 0);
        // .pl-form-cover: 120x120 radius12, 135deg #450af5/accent55/#c4efd9
        FrameLayout formCover = new FrameLayout(this);
        formCover.setBackground(Ui.detailPhGradient(12, this));
        formCover.setElevation(Ui.dp(this, 12));
        formCover.addView(Ui.icon(this, "note", 42, Color.WHITE),
                new FrameLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42),
                        Gravity.CENTER));
        LinearLayout.LayoutParams fcp = Ui.lp(Ui.dp(this, 120), Ui.dp(this, 120));
        fcp.gravity = Gravity.CENTER_HORIZONTAL;
        fcp.topMargin = Ui.dp(this, 4);
        fcp.bottomMargin = Ui.dp(this, 18);
        wrap.addView(formCover, fcp);
        wrap.addView(fieldLabel(I18n.t("playlist_name")));
        wrap.addView(input);
        styleDialog(dialogBuilder()
                .setTitle(I18n.t("create_playlist"))
                .setView(wrap)
                .setPositiveButton(I18n.t("create"), (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) return;
                    Store.Playlist p = store.createPlaylist(name, null);
                    if (addAfter != null) {
                        store.addToPlaylist(p, addAfter);
                        toast(fmt("added_to_fmt", name));
                    } else {
                        toast(fmt("created_playlist_fmt", name));
                        if ("library".equals(tab)) showTab("library");
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .create()).show();
    }

    private void showRenamePlaylist(final Store.Playlist playlist, final Runnable after) {
        final EditText input = input(I18n.t("playlist_name"), false);
        input.setText(playlist.name);
        input.setSelection(input.getText().length());
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), 0);
        wrap.addView(fieldLabel(I18n.t("playlist_name")));
        wrap.addView(input);
        styleDialog(dialogBuilder()
                .setTitle(I18n.t("rename_playlist"))
                .setView(wrap)
                .setPositiveButton(I18n.t("save"), (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) {
                        store.renamePlaylist(playlist, name);
                        toast(I18n.t("playlist_renamed"));
                        if (after != null) after.run();
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .create()).show();
    }

    private void showPlaylistMenu(final Store.Playlist p) {
        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry(I18n.t("play"), !p.tracks.isEmpty(),
                () -> playFromList(p.tracks, 0, p.name, true)));
        entries.add(new MenuEntry(I18n.t("shuffle"), !p.tracks.isEmpty(), () -> {
            store.shuffle = true;
            store.save();
            toast(I18n.t("shuffle_on"));
            playFromList(p.tracks, random.nextInt(p.tracks.size()), p.name, true);
        }));
        entries.add(new MenuEntry(I18n.t("rename"),
                () -> showRenamePlaylist(p, () -> { if ("library".equals(tab)) showTab("library"); })));
        entries.add(new MenuEntry(I18n.t("delete"),
                () -> confirmDialog(fmt("delete_playlist_fmt", p.name), () -> {
                    store.deletePlaylist(p);
                    toast(I18n.t("playlist_deleted"));
                    if ("library".equals(tab)) showTab("library");
                })));
        showMenuDialog(p.name, entries);
    }

    private void showSongMenu(final Store.Song song) {
        showSongMenuCtx(song, null, -1, null, -1, null);
    }

    private void showSongMenuInPlaylist(final Store.Song song, Store.Playlist playlist,
                                        int index, Runnable refresh) {
        showSongMenuCtx(song, playlist, index, refresh, -1, null);
    }

    private void showSongMenuInQueue(final Store.Song song, int userIndex, Runnable refresh) {
        showSongMenuCtx(song, null, -1, null, userIndex, refresh);
    }

    /** Menu lagu ala web; konteks playlist/antrean menambah Naikkan/Turunkan/Hapus. */
    private void showSongMenuCtx(final Store.Song song, final Store.Playlist playlist,
                                 final int plIndex, final Runnable plRefresh,
                                 final int queueIndex, final Runnable queueRefresh) {
        boolean fav = store.isFavorite(song.videoId);
        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry(I18n.t("play_next"), () -> playNext(song)));
        entries.add(new MenuEntry(I18n.t("add_to_queue"), () -> addToQueue(song)));
        entries.add(new MenuEntry(I18n.t(fav ? "favorited" : "favorite"), () -> {
            boolean now = store.toggleFavorite(song);
            toastFav(now);
            refreshPlayerUi();
        }));
        entries.add(new MenuEntry(I18n.t("add_to_playlist"), () -> showAddToPlaylist(song)));
        entries.add(new MenuEntry(I18n.t("download"), () -> downloadSong(song)));
        entries.add(new MenuEntry(I18n.t("share"), () -> shareSong(song)));
        if (!song.artistBrowseId.isEmpty() || !song.artist.isEmpty()) {
            entries.add(new MenuEntry(I18n.t("go_to_artist"), () -> goToArtist(song)));
        }
        if (queueIndex >= 0) {
            entries.add(new MenuEntry(I18n.t("move_up"), queueIndex > 0, () -> {
                if (queueIndex < userQueue.size()) {
                    Store.Song item = userQueue.remove(queueIndex);
                    userQueue.add(queueIndex - 1, item);
                    persistQueue();
                    if (queueRefresh != null) queueRefresh.run();
                }
            }));
            entries.add(new MenuEntry(I18n.t("move_down"),
                    queueIndex < userQueue.size() - 1, () -> {
                if (queueIndex < userQueue.size() - 1) {
                    Store.Song item = userQueue.remove(queueIndex);
                    userQueue.add(queueIndex + 1, item);
                    persistQueue();
                    if (queueRefresh != null) queueRefresh.run();
                }
            }));
            entries.add(new MenuEntry(I18n.t("remove_from_queue"), () -> {
                if (queueIndex < userQueue.size()) userQueue.remove(queueIndex);
                persistQueue();
                if (queueRefresh != null) queueRefresh.run();
            }));
        }
        if (playlist != null && plIndex >= 0) {
            entries.add(new MenuEntry(I18n.t("move_up"), plIndex > 0, () -> {
                if (store.moveInPlaylist(playlist, plIndex, -1) && plRefresh != null)
                    plRefresh.run();
            }));
            entries.add(new MenuEntry(I18n.t("move_down"),
                    plIndex < playlist.tracks.size() - 1, () -> {
                if (store.moveInPlaylist(playlist, plIndex, 1) && plRefresh != null)
                    plRefresh.run();
            }));
            entries.add(new MenuEntry(I18n.t("remove_from_playlist"), () -> {
                store.removeFromPlaylist(playlist, song.videoId);
                if (plRefresh != null) plRefresh.run();
            }));
        }
        showMenuDialog(song.title, entries);
    }

    /** Tambah ke playlist ala web: Putar berikutnya/Tambah ke antrean,
     *  buat playlist inline, Lagu Disukai toggle, tiap playlist
     *  cover+jumlah+tanda sudah ditambah (klik lagi = keluarkan),
     *  filter cari bila playlist > 6. */
    private void showAddToPlaylist(final Store.Song song) {
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), Ui.dp(this, 12));
        final AlertDialog[] holder = new AlertDialog[1];

        LinearLayout queueRow = Ui.row(this);
        TextView playNextBtn = Ui.pill(this, I18n.t("play_next"), false, v -> {
            playNext(song);
            if (holder[0] != null) holder[0].dismiss();
        });
        queueRow.addView(playNextBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) playNextBtn.getLayoutParams()).weight = 1;
        TextView addQueueBtn = Ui.pill(this, I18n.t("add_to_queue"), false, v -> {
            addToQueue(song);
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams aq = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        aq.weight = 1;
        aq.leftMargin = Ui.dp(this, 10);
        queueRow.addView(addQueueBtn, aq);
        wrap.addView(queueRow);

        final EditText nameInput = input(I18n.t("new_playlist_name"), false);
        wrap.addView(nameInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, Ui.dp(this, 10)));
        TextView createBtn = Ui.pill(this, I18n.t("create_and_add"), true, v -> {
            String name = nameInput.getText().toString().trim();
            if (name.isEmpty()) return;
            Store.Playlist p = store.createPlaylist(name, null);
            store.addToPlaylist(p, song);
            toast(fmt("added_to_fmt", name));
            if (holder[0] != null) holder[0].dismiss();
        });
        wrap.addView(createBtn, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView plLabel = Ui.heading(this, I18n.t("your_playlists").toUpperCase(Locale.US),
                11.5f, Ui.MUTED, 0.08f);
        wrap.addView(plLabel,
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 4), Ui.dp(this, 16), 0, Ui.dp(this, 8)));

        final LinearLayout listBox = Ui.col(this);
        final String[] filterQuery = {""};
        if (store.playlists.size() > 6) {
            final EditText filter = input(I18n.t("find_playlist"), false);
            filter.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
                @Override public void afterTextChanged(Editable s) {
                    filterQuery[0] = s.toString().trim().toLowerCase(Locale.US);
                    renderAddToPlaylistList(listBox, song, filterQuery[0], holder);
                }
            });
            wrap.addView(filter, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 8)));
        }
        wrap.addView(listBox);
        renderAddToPlaylistList(listBox, song, "", holder);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap);
        holder[0] = styleDialog(dialogBuilder()
                .setTitle(I18n.t("add_to_playlist"))
                .setView(scroll)
                .setNegativeButton(I18n.t("cancel"), null)
                .create());
        holder[0].show();
    }

    private void renderAddToPlaylistList(final LinearLayout listBox, final Store.Song song,
                                         final String filterQuery,
                                         final AlertDialog[] holder) {
        listBox.removeAllViews();
        // Baris Lagu Disukai (toggle favorit, lalu tutup ala web).
        boolean liked = store.isFavorite(song.videoId);
        LinearLayout likedRow = Ui.row(this);
        likedRow.setBackground(Ui.round(Ui.ELEVATED, Ui.RADIUS, this)); // .pl-pick
        likedRow.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
        FrameLayout heartBox = new FrameLayout(this);
        heartBox.setBackground(Ui.likedGradient(6, this));
        heartBox.setLayoutParams(Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        Ui.Icon heart = Ui.icon(this, "heart_fill", 20, Color.WHITE);
        heartBox.addView(heart, new FrameLayout.LayoutParams(
                Ui.dp(this, 20), Ui.dp(this, 20), Gravity.CENTER));
        likedRow.addView(heartBox);
        LinearLayout likedTexts = Ui.col(this);
        likedTexts.addView(Ui.heading(this, I18n.t("liked_songs"), 15,
                liked ? Ui.ACCENT : Ui.TEXT, -0.02f));
        likedTexts.addView(Ui.textW(this,
                store.favorites.size() + I18n.t("songs_count_suffix"), 12.5f, Ui.MUTED, 600),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
        LinearLayout.LayoutParams ltp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        ltp.weight = 1;
        ltp.leftMargin = Ui.dp(this, 12);
        likedRow.addView(likedTexts, ltp);
        if (liked) likedRow.addView(Ui.icon(this, "check", 17, Ui.ACCENT));
        likedRow.setOnClickListener(v -> {
            boolean now = store.toggleFavorite(song);
            toastFav(now);
            refreshPlayerUi();
            if (holder[0] != null) holder[0].dismiss();
        });
        listBox.addView(likedRow, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 6)));

        if (store.playlists.isEmpty()) {
            listBox.addView(Ui.text(this, I18n.t("no_playlists_yet"), 14, Ui.MUTED, false),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Ui.dp(this, 6), Ui.dp(this, 12), 0, Ui.dp(this, 6)));
            return;
        }
        for (final Store.Playlist p : store.playlists) {
            if (!filterQuery.isEmpty()
                    && !p.name.toLowerCase(Locale.US).contains(filterQuery)) continue;
            final boolean has = store.playlistHas(p, song.videoId);
            LinearLayout row = Ui.row(this);
            row.setBackground(Ui.round(Ui.ELEVATED, Ui.RADIUS, this)); // .pl-pick
            row.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            String thumb = p.tracks.isEmpty() ? "" : p.tracks.get(0).coverUrl();
            if (thumb.isEmpty()) {
                // .pl-pick-ph: 135deg #450af5, var(--accent) 70%
                FrameLayout ph = new FrameLayout(this);
                ph.setBackground(Ui.plPickPhGradient(6, this));
                ph.addView(Ui.icon(this, "note", 20, Color.WHITE),
                        new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20),
                                Gravity.CENTER));
                row.addView(ph, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            } else {
                Ui.Cover cover = Ui.cover(this, thumb, 44, false);
                cover.setRadiusDp(6);
                row.addView(cover, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
            }
            LinearLayout texts = Ui.col(this);
            texts.addView(Ui.ellipsize(Ui.heading(this, p.name, 15,
                    has ? Ui.ACCENT : Ui.TEXT, -0.02f), 1));
            String count = (has ? I18n.t("added_label") + " · " : "")
                    + p.tracks.size() + I18n.t("songs_count_suffix");
            texts.addView(Ui.textW(this, count, 12.5f, Ui.MUTED, 600),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 3), 0, 0));
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1;
            tp.leftMargin = Ui.dp(this, 12);
            row.addView(texts, tp);
            if (has) row.addView(Ui.icon(this, "check", 17, Ui.ACCENT));
            row.setOnClickListener(v -> {
                if (store.playlistHas(p, song.videoId)) {
                    store.removeFromPlaylist(p, song.videoId);
                    toast(fmt("removed_from_fmt", p.name));
                } else {
                    store.addToPlaylist(p, song);
                    toast(fmt("added_to_fmt", p.name));
                }
                renderAddToPlaylistList(listBox, song, filterQuery, holder);
            });
            listBox.addView(row, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 6)));
        }
    }

    private void showImportDialog() {
        final EditText input = input(
                "https://open.spotify.com/playlist/…", false);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), 0);
        // .pl-form-cover.im: 135deg #e13300, #ff8a00 50%, #ffd36b
        FrameLayout importCover = new FrameLayout(this);
        importCover.setBackground(Ui.importCoverGradient(12, this));
        importCover.setElevation(Ui.dp(this, 12));
        importCover.addView(Ui.icon(this, "download", 42, Color.WHITE),
                new FrameLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42),
                        Gravity.CENTER));
        LinearLayout.LayoutParams icp = Ui.lp(Ui.dp(this, 120), Ui.dp(this, 120));
        icp.gravity = Gravity.CENTER_HORIZONTAL;
        icp.topMargin = Ui.dp(this, 4);
        icp.bottomMargin = Ui.dp(this, 18);
        wrap.addView(importCover, icp);
        wrap.addView(fieldLabel("Link"));
        wrap.addView(input);
        TextView hint = Ui.text(this, I18n.t("import_hint"), 13, Ui.MUTED, false);
        wrap.addView(hint, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.END);
        TextView cancel = Ui.pill(this, I18n.t("cancel"), false, v -> {
            if (holder[0] != null) holder[0].dismiss();
        });
        actions.addView(cancel);
        final TextView go = Ui.pill(this, I18n.t("import_action"), true, null);
        go.setTextSize(13);
        LinearLayout.LayoutParams gp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        gp.leftMargin = Ui.dp(this, 10);
        actions.addView(go, gp);
        wrap.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, Ui.dp(this, 4)));
        go.setOnClickListener(v -> {
            String url = input.getText().toString().trim();
            if (url.isEmpty()) return;
            go.setEnabled(false);
            go.setText(I18n.t("importing_label"));
            importFromLink(url, hint, go, holder);
        });
        holder[0] = styleDialog(dialogBuilder()
                .setTitle(I18n.t("import_link"))
                .setView(wrap)
                .create());
        holder[0].show();
    }

    private void importFailed(String msg, TextView goBtn) {
        toast(fmt("import_failed_fmt", msg == null || msg.isEmpty()
                ? I18n.t("link_not_recognized") : msg));
        if (goBtn != null) {
            goBtn.setEnabled(true);
            goBtn.setText(I18n.t("import_action"));
        }
    }

    /** Impor link ala web: playlist/album -> playlist lokal, lagu ->
     *  langsung diputar (metadata dari next), artis -> halaman artis,
     *  Spotify -> dicocokkan per lagu ke katalog dengan progres. */
    private void importFromLink(final String url, final TextView hint,
                                final TextView goBtn, final AlertDialog[] holder) {
        JSONObject payload = new JSONObject();
        try { payload.put("url", url); } catch (Exception ignored) {}
        Core.callAsync("resolve", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                String kind = data.optString("kind");
                if ("spotify".equals(kind)) {
                    String type = data.optString("type");
                    if (!"playlist".equals(type) && !"album".equals(type)) {
                        importFailed(I18n.t("link_not_recognized"), goBtn);
                        return;
                    }
                    importSpotify(type, data.optString("id"), hint, goBtn, holder);
                } else if ("song".equals(kind)) {
                    if (holder[0] != null) holder[0].dismiss();
                    playImportedSong(data.optString("videoId"));
                } else if ("artist".equals(kind)) {
                    if (holder[0] != null) holder[0].dismiss();
                    String id = data.optString("id");
                    if (id.isEmpty()) id = data.optString("browseId");
                    JSONObject seed = new JSONObject();
                    try { seed.put("type", "artist"); } catch (Exception ignored) {}
                    openCatalogDetail(id, "", seed);
                } else if ("playlist".equals(kind) || "album".equals(kind)) {
                    String id = data.optString("id");
                    if (id.isEmpty()) id = data.optString("browseId");
                    importBrowse(id, hint, goBtn, holder);
                } else {
                    importFailed(I18n.t("link_not_recognized"), goBtn);
                }
            }
            @Override public void onError(String err) {
                importFailed(I18n.t("link_not_recognized"), goBtn);
            }
        });
    }

    /** Link lagu: ambil metadata (judul/artis/cover) dari next, lalu putar. */
    private void playImportedSong(final String videoId) {
        if (videoId == null || videoId.isEmpty()) {
            toast(fmt("import_failed_fmt", I18n.t("link_not_recognized")));
            return;
        }
        toast(I18n.t("resolving_link"));
        JSONObject payload = new JSONObject();
        try { payload.put("videoId", videoId); } catch (Exception ignored) {}
        Core.callAsync("next", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                lyricsBrowseId = data.optString("lyricsBrowseId");
                relatedBrowseId = data.optString("relatedBrowseId");
                List<Store.Song> radio = songsFromQueue(data.optJSONArray("queue"));
                Store.Song song = null;
                for (Store.Song q : radio) {
                    if (videoId.equals(q.videoId)) { song = q; break; }
                }
                if (song == null && !radio.isEmpty()) song = radio.get(0);
                if (song == null) {
                    song = new Store.Song(videoId, I18n.t("loading_song"), "", "", "", "");
                }
                // Antrean = lagu ini + radio sesudahnya (tanpa duplikat lagu).
                List<Store.Song> list = new ArrayList<Store.Song>();
                list.add(song);
                for (Store.Song q : radio) {
                    if (!q.videoId.equals(song.videoId)) list.add(q);
                }
                playFromList(list, 0, "", true);
            }
            @Override public void onError(String err) {
                Store.Song song = new Store.Song(
                        videoId, I18n.t("loading_song"), "", "", "", "");
                playSingle(song, true);
            }
        });
    }

    private void importSpotify(String type, String id, final TextView hint,
                               final TextView goBtn, final AlertDialog[] holder) {
        JSONObject payload = new JSONObject();
        try { payload.put("type", type); payload.put("id", id); } catch (Exception ignored) {}
        Core.callAsync("importSpotify", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                JSONArray tracks = data.optJSONArray("tracks");
                String title = data.optString("title");
                if (title.isEmpty()) title = I18n.t("imported_playlist_name");
                if (tracks == null || tracks.length() == 0) {
                    importFailed(I18n.t("spotify_not_found"), goBtn);
                    return;
                }
                List<JSONObject> list = new ArrayList<JSONObject>();
                for (int i = 0; i < Math.min(tracks.length(), 100); i++) {
                    JSONObject t = tracks.optJSONObject(i);
                    if (t != null) list.add(t);
                }
                matchSpotifyTracks(title, list, 0, new ArrayList<Store.Song>(),
                        hint, goBtn, holder);
            }
            @Override public void onError(String err) {
                String low = err == null ? "" : err.toLowerCase(Locale.US);
                importFailed(low.contains("404") || low.contains("tidak ditemukan")
                        || low.contains("privat")
                        ? I18n.t("spotify_not_found") : err, goBtn);
            }
        });
    }

    /** Cocokkan lagu Spotify satu per satu via pencarian katalog (filter lagu). */
    private void matchSpotifyTracks(final String title, final List<JSONObject> tracks,
                                    final int index, final List<Store.Song> matched,
                                    final TextView hint, final TextView goBtn,
                                    final AlertDialog[] holder) {
        if (index >= tracks.size()) {
            if (matched.isEmpty()) {
                importFailed(I18n.t("no_songs_matched"), goBtn);
                return;
            }
            if (holder[0] != null) holder[0].dismiss();
            int missing = tracks.size() - matched.size();
            saveImported(title, matched, missing, tracks.size());
            return;
        }
        String progress = fmt("matching_fmt", index + 1, tracks.size());
        if (hint != null) hint.setText(progress);
        if (goBtn != null) goBtn.setText(progress);
        JSONObject track = tracks.get(index);
        String query = (track.optString("title") + " " + track.optString("artist")).trim();
        JSONObject payload = new JSONObject();
        try {
            payload.put("q", query);
            payload.put("filter", "songs");
        } catch (Exception ignored) {}
        Core.callAsync("search", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                Store.Song hit = firstSongHit(data);
                if (hit != null) {
                    boolean dup = false;
                    for (Store.Song s : matched) {
                        if (s.videoId.equals(hit.videoId)) { dup = true; break; }
                    }
                    if (!dup) matched.add(hit);
                }
                matchSpotifyTracks(title, tracks, index + 1, matched, hint, goBtn, holder);
            }
            @Override public void onError(String err) {
                matchSpotifyTracks(title, tracks, index + 1, matched, hint, goBtn, holder);
            }
        });
    }

    private Store.Song firstSongHit(JSONObject data) {
        JSONArray sections = data == null ? null : data.optJSONArray("sections");
        if (sections == null) return null;
        for (int i = 0; i < sections.length(); i++) {
            JSONObject sec = sections.optJSONObject(i);
            JSONArray items = sec == null ? null : sec.optJSONArray("items");
            if (items == null) continue;
            for (int j = 0; j < items.length(); j++) {
                JSONObject item = items.optJSONObject(j);
                if (item == null || item.optString("videoId").isEmpty()) continue;
                String type = item.optString("type");
                if ("song".equals(type) || type.isEmpty()) return songOf(item);
            }
        }
        return null;
    }

    private void importBrowse(String browseId, final TextView hint,
                              final TextView goBtn, final AlertDialog[] holder) {
        JSONObject payload = new JSONObject();
        try { payload.put("id", browseId); } catch (Exception ignored) {}
        Core.callAsync("browse", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                List<Store.Song> tracks = songsFromQueue(data.optJSONArray("tracks"));
                if (tracks.isEmpty()) {
                    toast(I18n.t("no_tracks_private"));
                    if (goBtn != null) {
                        goBtn.setEnabled(true);
                        goBtn.setText(I18n.t("import_action"));
                    }
                    return;
                }
                JSONObject header = data.optJSONObject("header");
                String title = header == null ? "" : header.optString("title");
                if (title.isEmpty()) title = I18n.t("imported_playlist_name");
                if (holder[0] != null) holder[0].dismiss();
                saveImported(title, tracks, 0, tracks.size());
            }
            @Override public void onError(String err) { importFailed(err, goBtn); }
        });
    }

    private void saveImported(String title, List<Store.Song> tracks,
                              int missing, int total) {
        if (tracks.isEmpty()) { toast(I18n.t("no_tracks_private")); return; }
        Store.Playlist p = store.createPlaylist(title, null);
        for (Store.Song s : tracks) {
            if (!store.playlistHas(p, s.videoId)) p.tracks.add(s);
        }
        store.save();
        store.pushPlaylistTracks(p);
        if (missing > 0) toast(fmt("imported_missing_fmt", title, p.tracks.size(), missing));
        else toast(fmt("imported_fmt", title, p.tracks.size()));
        libraryTab = "playlists";
        showTab("library");
    }

    // ================= Cadangkan / Pulihkan (format web) =================
    private void startBackup() {
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            String date = new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date());
            intent.putExtra(Intent.EXTRA_TITLE, "azusa-music-backup-" + date + ".json");
            startActivityForResult(intent, REQ_BACKUP);
        } catch (Exception e) {
            toast(I18n.t("error"));
        }
    }

    private void startRestore() {
        try {
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            startActivityForResult(intent, REQ_RESTORE);
        } catch (Exception e) {
            toast(I18n.t("error"));
        }
    }

    /** Format persis web: app/version/exportedAt + favorit, playlist,
     *  riwayat, tersimpan, statistik (map videoId), pengaturan. */
    private String backupJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("app", "azusa-music");
            o.put("version", 2);
            java.text.SimpleDateFormat iso = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
            iso.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            o.put("exportedAt", iso.format(new Date()));
            JSONArray fav = new JSONArray();
            for (Store.Song s : store.favorites) fav.put(s.toJson());
            o.put("favorites", fav);
            JSONArray pls = new JSONArray();
            for (Store.Playlist p : store.playlists) pls.put(p.toJson());
            o.put("playlists", pls);
            JSONArray hist = new JSONArray();
            for (Store.Song s : store.history) hist.put(s.toJson());
            o.put("history", hist);
            JSONArray sav = new JSONArray();
            for (Store.SavedItem it : store.saved) sav.put(it.toJson());
            o.put("saved", sav);
            JSONObject stats = new JSONObject();
            for (Map.Entry<String, Integer> e : store.playCounts.entrySet()) {
                Store.Song s = store.statSongs.get(e.getKey());
                JSONObject row = new JSONObject();
                row.put("title", s == null ? "" : s.title);
                row.put("artist", s == null ? "" : s.artist);
                row.put("thumbnail", s == null ? "" : s.thumbnail);
                row.put("plays", e.getValue().intValue());
                Long secs = store.statSecs.get(e.getKey());
                long secsVal = secs == null ? 0 : secs;
                if (secsVal <= 0 && s != null) {
                    // Data lama tanpa detik dengar: estimasi dari durasi lagu.
                    secsVal = parseDurationMs(s.duration) / 1000L * e.getValue();
                }
                row.put("secs", secsVal);
                Long last = store.statLast.get(e.getKey());
                row.put("last", last == null ? 0 : last.longValue());
                stats.put(e.getKey(), row);
            }
            o.put("stats", stats);
            JSONObject settings = new JSONObject();
            settings.put("theme", store.theme);
            settings.put("lang", store.lang);
            settings.put("accent", store.accent);
            settings.put("vol", Math.round(store.volume * 100));
            settings.put("sb_on", store.sbOn);
            settings.put("yt_hq", store.ytHq);
            o.put("settings", settings);
        } catch (Exception ignored) {}
        try { return o.toString(2); } catch (Exception e) { return o.toString(); }
    }

    private List<Store.Song> songsFromBackupArray(JSONArray arr) {
        List<Store.Song> out = new ArrayList<Store.Song>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject so = arr.optJSONObject(i);
            if (so == null) continue;
            Store.Song s = Store.Song.fromJson(so);
            if (!s.videoId.isEmpty()) out.add(s);
        }
        return out;
    }

    private void restoreFromJson(String json) {
        try {
            JSONObject o = new JSONObject(json);
            String app = o.optString("app");
            boolean knownApp = "azusa-music".equals(app) || "rich-music".equals(app)
                    || "smw".equals(app);
            boolean hasLib = o.optJSONArray("favorites") != null
                    || o.optJSONArray("playlists") != null
                    || o.optJSONArray("saved") != null
                    || o.optJSONArray("history") != null;
            // Format lama aplikasi (tanpa penanda app) tetap diterima.
            if (!knownApp && !app.isEmpty()) {
                toast(fmt("restore_failed_fmt", I18n.t("not_backup")));
                return;
            }
            if (!hasLib) {
                toast(fmt("restore_failed_fmt", knownApp
                        ? I18n.t("backup_empty") : I18n.t("not_backup")));
                return;
            }
            if (o.optJSONArray("favorites") != null)
                store.favorites = songsFromBackupArray(o.optJSONArray("favorites"));
            if (o.optJSONArray("playlists") != null) {
                List<Store.Playlist> pls = new ArrayList<Store.Playlist>();
                JSONArray plsArr = o.optJSONArray("playlists");
                for (int i = 0; i < plsArr.length(); i++) {
                    JSONObject po = plsArr.optJSONObject(i);
                    if (po == null) continue;
                    Store.Playlist p = Store.Playlist.fromJson(po);
                    // Playlist web lokal (local_...) / uuid akun lain: jadikan lokal
                    // agar terunggah sebagai playlist akun ini.
                    if (!p.id.startsWith("local-"))
                        p.id = "local-" + System.currentTimeMillis() + "-" + i;
                    pls.add(p);
                }
                store.playlists = pls;
            }
            if (o.optJSONArray("history") != null)
                store.history = songsFromBackupArray(o.optJSONArray("history"));
            if (o.optJSONArray("saved") != null) {
                List<Store.SavedItem> sav = new ArrayList<Store.SavedItem>();
                JSONArray savArr = o.optJSONArray("saved");
                for (int i = 0; i < savArr.length(); i++) {
                    JSONObject so = savArr.optJSONObject(i);
                    if (so == null) continue;
                    Store.SavedItem it = Store.SavedItem.fromJson(so);
                    if (!it.browseId.isEmpty()) sav.add(it);
                }
                store.saved = sav;
            }
            JSONObject stats = o.optJSONObject("stats");
            if (stats != null) restoreStats(stats);
            JSONObject settings = o.optJSONObject("settings");
            if (settings != null) restoreSettings(settings);
            store.save();
            store.pushAllLibrary();
            toast(I18n.t("library_restored"));
            Ui.apply(store.theme, store.accent);
            I18n.lang = store.lang;
            applyPlayerSettings();
            if (inApp) { buildShell(); showTab(tab); }
        } catch (Exception e) {
            toast(fmt("restore_failed_fmt", I18n.t("backup_empty")));
        }
    }

    /** Statistik web: map videoId -> {title,artist,thumbnail,plays,secs,last}.
     *  Format internal lama aplikasi juga diterima. */
    private void restoreStats(JSONObject stats) {
        store.playCounts.clear();
        store.statSongs.clear();
        store.statSecs.clear();
        store.statLast.clear();
        store.totalPlays = 0;
        store.totalMinutes = 0;
        if (stats.has("counts") || stats.has("songs")) {
            JSONObject counts = stats.optJSONObject("counts");
            JSONObject songs = stats.optJSONObject("songs");
            JSONObject secs = stats.optJSONObject("secs");
            JSONObject last = stats.optJSONObject("last");
            store.totalPlays = stats.optLong("totalPlays");
            store.totalMinutes = stats.optDouble("totalMinutes");
            if (counts != null) {
                java.util.Iterator<String> it = counts.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    store.playCounts.put(k, counts.optInt(k));
                }
            }
            if (songs != null) {
                java.util.Iterator<String> it = songs.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    JSONObject so = songs.optJSONObject(k);
                    if (so != null) store.statSongs.put(k, Store.Song.fromJson(so));
                }
            }
            if (secs != null) {
                java.util.Iterator<String> it = secs.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    store.statSecs.put(k, secs.optLong(k));
                }
            }
            if (last != null) {
                java.util.Iterator<String> it = last.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    store.statLast.put(k, last.optLong(k));
                }
            }
            return;
        }
        java.util.Iterator<String> it = stats.keys();
        while (it.hasNext()) {
            String videoId = it.next();
            JSONObject row = stats.optJSONObject(videoId);
            if (row == null) continue;
            int plays = row.optInt("plays");
            long secs = row.optLong("secs");
            store.playCounts.put(videoId, plays);
            store.statSongs.put(videoId, new Store.Song(videoId,
                    row.optString("title"), row.optString("artist"), "",
                    row.optString("thumbnail"), ""));
            store.statSecs.put(videoId, secs);
            store.statLast.put(videoId, row.optLong("last"));
            store.totalPlays += plays;
            store.totalMinutes += secs / 60.0;
        }
    }

    private void restoreSettings(JSONObject settings) {
        String theme = settings.optString("theme");
        if ("light".equals(theme) || "dark".equals(theme)) store.theme = theme;
        String lang = settings.optString("lang");
        if ("id".equals(lang) || "en".equals(lang)) store.lang = lang;
        String accent = settings.optString("accent");
        for (String name : Ui.ACCENT_NAMES) {
            if (name.equals(accent)) store.accent = accent;
        }
        if (settings.has("vol")) {
            double vol = settings.optDouble("vol", 100);
            // Web: 0-100. Toleran format 0-1 lama.
            store.volume = (float) Math.max(0, Math.min(1, vol > 1 ? vol / 100.0 : vol));
        }
        if (settings.has("sb_on")) store.sbOn = settings.optBoolean("sb_on", store.sbOn);
        if (settings.has("yt_hq")) store.ytHq = settings.optBoolean("yt_hq", store.ytHq);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_BACKUP) {
            new Thread(() -> {
                try {
                    OutputStream out = getContentResolver().openOutputStream(uri);
                    if (out == null) throw new Exception("no stream");
                    out.write(backupJson().getBytes("UTF-8"));
                    out.close();
                    handler.post(() -> toast(I18n.t("backup_downloaded")));
                } catch (Exception e) {
                    handler.post(() -> toast(I18n.t("error")));
                }
            }).start();
        } else if (requestCode == REQ_RESTORE) {
            new Thread(() -> {
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    if (in == null) throw new Exception("no stream");
                    BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line);
                    reader.close();
                    final String json = sb.toString();
                    handler.post(() -> restoreFromJson(json));
                } catch (Exception e) {
                    handler.post(() -> toast(fmt("restore_failed_fmt",
                            I18n.t("restore_unreadable"))));
                }
            }).start();
        }
    }

    // ================= Pengaturan =================
    private View settingsCard(String title) {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.roundStroke(Ui.CARD, Ui.BORDER, Ui.RADIUS_LG, this)); // .set-card
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        card.addView(Ui.heading(this, title, 18, Ui.TEXT, -0.02f),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, 0, 0, Ui.dp(this, 6)));
        return card;
    }

    private View settingsRow(String label, View control) {
        LinearLayout row = Ui.row(this);
        row.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14)); // .set-item
        TextView t = Ui.text(this, label, 15, Ui.TEXT, true);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        row.addView(t, tp);
        if (control != null) row.addView(control);
        return row;
    }

    private View segmented(String[] labels, int selected, final java.util.function.IntConsumer onPick) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.round(Ui.HOVER, 999, this)); // .seg bg --hover
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView seg = Ui.text(this, labels[i], 14,
                    i == selected ? Ui.chipOnFg() : Ui.MUTED, true);
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(Ui.dp(this, 18), Ui.dp(this, 8), Ui.dp(this, 18), Ui.dp(this, 8));
            seg.setMinHeight(Ui.dp(this, Ui.TOUCH));
            if (i == selected) seg.setBackground(Ui.round(Ui.chipOnBg(), 999, this));
            seg.setOnClickListener(v -> onPick.accept(idx));
            row.addView(seg);
        }
        return row;
    }

    private View togglePill(boolean on, final Runnable onToggle) {
        TextView t = Ui.chip(this, on ? "ON" : "OFF", on, v -> onToggle.run());
        t.setMinWidth(Ui.dp(this, 72));
        return t;
    }

    private View buildSettings() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col, "settings");
        col.addView(Ui.heading(this, I18n.t("settings"), 28, Ui.TEXT, -0.045f),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 22)));

        // Akun
        LinearLayout account = (LinearLayout) settingsCard(I18n.t("account"));
        LinearLayout who = Ui.row(this);
        FrameLayout avatar = new FrameLayout(this);
        avatar.setBackground(Ui.round(Ui.ACCENT, 999, this));
        avatar.setLayoutParams(Ui.lp(Ui.dp(this, 56), Ui.dp(this, 56)));
        String name = store.displayName();
        String initial = name.isEmpty() ? "A" : name.substring(0, 1).toUpperCase(Locale.US);
        TextView initialView = Ui.heading(this, initial, 24, Ui.ON_ACCENT, 0);
        initialView.setGravity(Gravity.CENTER);
        avatar.addView(initialView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        who.addView(avatar);
        LinearLayout whoTexts = Ui.col(this);
        whoTexts.addView(Ui.ellipsize(Ui.text(this, name, 17, Ui.TEXT, true), 1));
        whoTexts.addView(Ui.ellipsize(Ui.text(this, store.userEmail(), 13, Ui.MUTED, false), 1));
        LinearLayout.LayoutParams wp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        wp.weight = 1;
        wp.leftMargin = Ui.dp(this, 14);
        who.addView(whoTexts, wp);
        account.addView(who, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));
        final EditText nameInput = input(I18n.t("display_name"), false);
        nameInput.setText(name);
        account.addView(nameInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 10)));
        TextView saveName = Ui.pill(this, I18n.t("save_name"), false, v -> {
            final String newName = nameInput.getText().toString().trim();
            if (newName.isEmpty()) return;
            JSONObject payload = new JSONObject();
            try {
                payload.put("accessToken", store.accessToken());
                payload.put("name", newName);
            } catch (Exception ignored) {}
            Core.callAsync("authUpdateName", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    JSONObject u = store.session == null ? null : store.session.optJSONObject("user");
                    if (u != null) {
                        try { u.put("displayName", newName); } catch (Exception ignored) {}
                    }
                    store.save();
                    store.pushProfile();
                    toast(I18n.t("name_saved"));
                    showTab("settings");
                }
                @Override public void onError(String err) { toast(err); }
            });
        });
        account.addView(saveName, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView logoutBtn = Ui.pill(this, I18n.t("logout"), false, v -> logout());
        account.addView(logoutBtn, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        final boolean[] deleteArmed = {false};
        final TextView deleteBtn = Ui.text(this, I18n.t("delete_account"), 14, 0xFFFF8A8A, true);
        deleteBtn.setGravity(Gravity.CENTER);
        deleteBtn.setMinHeight(Ui.dp(this, 48));
        deleteBtn.setOnClickListener(v -> {
            if (!deleteArmed[0]) {
                deleteArmed[0] = true;
                deleteBtn.setText(I18n.t("confirm_delete"));
                handler.postDelayed(() -> {
                    deleteArmed[0] = false;
                    deleteBtn.setText(I18n.t("delete_account"));
                }, 4000);
                return;
            }
            deleteBtn.setText(I18n.t("loading"));
            store.deleteAllUserData(() -> { toast(I18n.t("account_deleted")); logout(); });
        });
        account.addView(deleteBtn, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        col.addView(account, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        // Tampilan
        LinearLayout appearance = (LinearLayout) settingsCard(I18n.t("appearance"));
        appearance.addView(settingsRow(I18n.t("theme"), segmented(
                new String[]{I18n.t("dark"), I18n.t("light")},
                Ui.dark ? 0 : 1,
                idx -> {
                    store.theme = idx == 0 ? "dark" : "light";
                    rebuildUi();
                })));
        appearance.addView(Ui.text(this, I18n.t("theme_color"), 15, Ui.TEXT, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 12), 0, Ui.dp(this, 10)));
        LinearLayout dots = Ui.row(this);
        for (int i = 0; i < Ui.ACCENTS.length; i++) {
            final int idx = i;
            FrameLayout dot = new FrameLayout(this);
            boolean selected = Ui.ACCENT_NAMES[i].equals(store.accent);
            android.graphics.drawable.GradientDrawable dotBg = Ui.round(Ui.ACCENTS[i], 999, this);
            if (selected) dotBg.setStroke(Math.max(2, Ui.dp(this, 2)), Ui.TEXT);
            dot.setBackground(dotBg);
            if (selected) dot.setElevation(Ui.dp(this, 2)); // ring 0 0 0 2px card,0 0 0 4px text (aproksimasi)
            LinearLayout.LayoutParams dp = Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44));
            if (i > 0) dp.leftMargin = Ui.dp(this, 10);
            dot.setLayoutParams(dp);
            // .accent-dot.on web: tanpa ikon check, hanya ring.
            dot.setOnClickListener(v -> {
                store.accent = Ui.ACCENT_NAMES[idx];
                rebuildUi();
            });
            dots.addView(dot);
        }
        appearance.addView(dots);
        appearance.addView(settingsRow(I18n.t("language"), segmented(
                new String[]{"Indonesia", "English"},
                "en".equals(store.lang) ? 1 : 0,
                idx -> {
                    store.lang = idx == 0 ? "id" : "en";
                    rebuildUi();
                })));
        col.addView(appearance, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        // Data
        LinearLayout data = (LinearLayout) settingsCard(I18n.t("data"));
        data.addView(Ui.text(this, I18n.t("backup_library"), 15, Ui.TEXT, false));
        data.addView(Ui.text(this, I18n.t("backup_desc"), 13, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, Ui.dp(this, 12)));
        LinearLayout dataActions = Ui.row(this);
        TextView backupBtn = Ui.pill(this, I18n.t("backup_library"), false, v -> startBackup());
        dataActions.addView(backupBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) backupBtn.getLayoutParams()).weight = 1;
        TextView restoreBtn = Ui.pill(this, I18n.t("restore_library"), false, v -> startRestore());
        LinearLayout.LayoutParams rp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.weight = 1;
        rp.leftMargin = Ui.dp(this, 10);
        dataActions.addView(restoreBtn, rp);
        data.addView(dataActions);
        data.addView(Ui.text(this, I18n.t("clear_history"), 15, Ui.TEXT, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, 0));
        data.addView(Ui.text(this, I18n.t("clear_history_desc"), 13, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, Ui.dp(this, 4)));
        final boolean[] clearArmed = {false};
        final TextView clearBtn = Ui.text(this, I18n.t("clear_history"), 14, 0xFFFF8A8A, true);
        clearBtn.setGravity(Gravity.CENTER);
        clearBtn.setMinHeight(Ui.dp(this, 48));
        clearBtn.setOnClickListener(v -> {
            if (!clearArmed[0]) {
                clearArmed[0] = true;
                clearBtn.setText(I18n.t("confirm_again"));
                handler.postDelayed(() -> {
                    clearArmed[0] = false;
                    clearBtn.setText(I18n.t("clear_history"));
                }, 4000);
                return;
            }
            store.clearHistory();
            toast(I18n.t("history_cleared"));
            showTab("settings");
        });
        data.addView(clearBtn, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        col.addView(data, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        // Pemutaran
        LinearLayout playback = (LinearLayout) settingsCard(I18n.t("playback"));
        playback.addView(settingsRow("SponsorBlock", togglePill(store.sbOn, () -> {
            store.sbOn = !store.sbOn;
            store.save();
            store.pushSettings();
            applyPlayerSettings();
            showTab("settings");
        })));
        playback.addView(settingsRow(I18n.t("autoplay"), togglePill(store.autoplay, () -> {
            store.autoplay = !store.autoplay;
            store.save();
            store.pushSettings();
            showTab("settings");
        })));
        TextView guideTitle = Ui.text(this, I18n.t("battery_guide"), 15, Ui.TEXT, true);
        playback.addView(guideTitle, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, Ui.dp(this, 6)));
        TextView guide = Ui.text(this, I18n.t("battery_guide_text"), 13, Ui.MUTED, false);
        playback.addView(guide);
        TextView appSettings = Ui.pill(this, I18n.t("open_app_settings"), false, v -> {
            try {
                Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) { toast(I18n.t("error")); }
        });
        playback.addView(appSettings, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, 0));
        TextView batteryBtn = Ui.pill(this, I18n.t("request_battery"), false, v -> {
            try {
                Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:" + getPackageName()));
                startActivity(intent);
            } catch (Exception e) {
                try {
                    startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
                } catch (Exception e2) { toast(I18n.t("error")); }
            }
        });
        playback.addView(batteryBtn, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        col.addView(playback, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        // Tentang
        LinearLayout about = (LinearLayout) settingsCard(I18n.t("about"));
        LinearLayout aboutHead = Ui.row(this); // .about-head baris gap14
        aboutHead.addView(logoMark(56));
        LinearLayout aboutTexts = Ui.col(this);
        aboutTexts.addView(Ui.heading(this, "Azusa Music", 20, Ui.TEXT, -0.02f));
        aboutTexts.addView(Ui.text(this, I18n.t("version"), 13, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 2), 0, 0));
        LinearLayout.LayoutParams atp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        atp.weight = 1;
        atp.leftMargin = Ui.dp(this, 14);
        aboutHead.addView(aboutTexts, atp);
        about.addView(aboutHead, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        TextView credit = Ui.text(this, I18n.t("about_desc"), 13, Ui.MUTED, false);
        about.addView(credit, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        TextView syncNote = Ui.text(this, I18n.t("about_sync"), 13, Ui.MUTED, false);
        about.addView(syncNote, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        TextView madeBy = Ui.text(this, I18n.t("about_credit"), 13, Ui.TEXT, true);
        about.addView(madeBy, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));
        col.addView(about);
        return scroll;
    }

    // ================= Pemutaran =================
    /** Tap lagu yang sama saat masih loading: abaikan (dedupe), cukup
     *  segarkan indikator loading. Makin dipencet tidak makin lama. */
    private boolean isLoadingSame(Store.Song song) {
        boolean same = song != null && current != null && !cuedOnly
                && song.videoId.equals(current.videoId) && player.isLoading();
        if (same) refreshPlayerUi();
        return same;
    }

    private void playSingle(Store.Song song, boolean openNp) {
        if (isLoadingSame(song)) { if (openNp) openNowPlaying(); return; }
        queue.clear();
        queue.add(song);
        qIndex = 0;
        queueContext = "";
        startCurrent(true);
        // Radio menyusul: bunyi dulu, antrean radio tidak berebut
        // jaringan dengan resolve lagu yang ditap.
        if (store.autoplay) {
            handler.postDelayed(() -> {
                if (current != null && song.videoId.equals(current.videoId)) {
                    fetchRadio(song, true);
                }
            }, 3000);
        }
        if (openNp) openNowPlaying();
    }

    private void playFromList(List<Store.Song> list, int index, String context, boolean openNp) {
        if (list.isEmpty() || index < 0 || index >= list.size()) return;
        if (isLoadingSame(list.get(index))) { if (openNp) openNowPlaying(); return; }
        queue.clear();
        queue.addAll(list);
        qIndex = index;
        queueContext = context == null ? "" : context;
        startCurrent(true);
        if (openNp) openNowPlaying();
    }

    private void startCurrent(boolean record) {
        if (qIndex < 0 || qIndex >= queue.size()) return;
        current = queue.get(qIndex);
        cuedOnly = false;
        lyricsData = null;
        lyricsForVideoId = "";
        relatedData = null;
        requestNotifPermission();
        applyPlayerSettings();
        player.play(current.videoId, current.title, current.artist, current.thumbnail);
        if (record) {
            long durMs = parseDurationMs(current.duration);
            store.recordPlay(current, durMs);
        }
        persistQueue();
        refreshPlayerUi();
        if (nowPlayingLayer != null) rebuildNowPlaying();
        prefetchNext();
    }

    /** Resolve URL lagu berikutnya di background (cache core) supaya
     *  next/auto-advance tinggal prepare player. */
    private void prefetchNext() {
        Store.Song nextSong = null;
        if (!userQueue.isEmpty()) nextSong = userQueue.get(0);
        else if (qIndex + 1 < queue.size()) nextSong = queue.get(qIndex + 1);
        if (nextSong != null) player.prefetch(nextSong.videoId);
    }

    private long parseDurationMs(String duration) {
        if (duration == null || duration.isEmpty()) return 0;
        try {
            String[] parts = duration.split(":");
            long sec = 0;
            for (String p : parts) sec = sec * 60 + Long.parseLong(p.trim());
            return sec * 1000;
        } catch (Exception e) {
            try { return (long) (Double.parseDouble(duration) * 1000); }
            catch (Exception e2) { return 0; }
        }
    }

    private void fetchRadio(final Store.Song seed, final boolean appendToQueue) {
        JSONObject payload = new JSONObject();
        try { payload.put("videoId", seed.videoId); } catch (Exception ignored) {}
        Core.callAsync("next", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                lyricsBrowseId = data.optString("lyricsBrowseId");
                relatedBrowseId = data.optString("relatedBrowseId");
                if (appendToQueue && current != null
                        && seed.videoId.equals(current.videoId)) {
                    List<Store.Song> radio = songsFromQueue(data.optJSONArray("queue"));
                    for (Store.Song s : radio) {
                        if (!inQueue(s.videoId)) queue.add(s);
                    }
                    persistQueue();
                    prefetchNext();
                    if (nowPlayingLayer != null && "queue".equals(npTab)) rebuildNowPlaying();
                }
            }
            @Override public void onError(String err) {}
        });
    }

    private boolean inQueue(String videoId) {
        for (Store.Song s : queue) if (s.videoId.equals(videoId)) return true;
        for (Store.Song s : userQueue) if (s.videoId.equals(videoId)) return true;
        return false;
    }

    private void playNext(Store.Song song) {
        if (current == null) { playSingle(song, true); return; }
        if (song.videoId.equals(current.videoId)) {
            toast(I18n.t("already_in_queue"));
            return;
        }
        // Sudah di antrean kamu: pindah ke paling depan.
        userQueue.removeIf(s -> s.videoId.equals(song.videoId));
        userQueue.add(0, song);
        persistQueue();
        player.prefetch(song.videoId);
        toast(I18n.t("will_play_next"));
        if (nowPlayingLayer != null) rebuildNowPlaying();
    }

    private void addToQueue(Store.Song song) {
        if (current == null) { playSingle(song, true); return; }
        if (song.videoId.equals(current.videoId) || inQueue(song.videoId)) {
            toast(I18n.t("already_in_queue"));
            return;
        }
        userQueue.add(song);
        persistQueue();
        prefetchNext();
        toast(I18n.t("added_to_queue"));
        if (nowPlayingLayer != null) rebuildNowPlaying();
    }

    private void next(boolean auto) {
        if (current == null) return;
        if (auto && store.repeat == 2) {
            player.seekTo(0);
            player.resume();
            return;
        }
        if (!userQueue.isEmpty()) {
            Store.Song s = userQueue.remove(0);
            queue.add(qIndex + 1, s);
            qIndex++;
            startCurrent(true);
            return;
        }
        if (queue.isEmpty()) return;
        if (store.shuffle && queue.size() > 1) {
            int idx;
            do { idx = random.nextInt(queue.size()); } while (idx == qIndex);
            qIndex = idx;
            startCurrent(true);
            return;
        }
        if (qIndex + 1 < queue.size()) {
            qIndex++;
            startCurrent(true);
            return;
        }
        if (store.repeat == 1) {
            qIndex = 0;
            startCurrent(true);
            return;
        }
        if (store.autoplay) {
            final Store.Song seed = current;
            JSONObject payload = new JSONObject();
            try { payload.put("videoId", seed.videoId); } catch (Exception ignored) {}
            Core.callAsync("next", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    lyricsBrowseId = data.optString("lyricsBrowseId");
                    relatedBrowseId = data.optString("relatedBrowseId");
                    List<Store.Song> radio = songsFromQueue(data.optJSONArray("queue"));
                    boolean added = false;
                    for (Store.Song s : radio) {
                        if (!inQueue(s.videoId)) { queue.add(s); added = true; }
                    }
                    if (added && qIndex + 1 < queue.size()) {
                        qIndex++;
                        startCurrent(true);
                    } else {
                        player.pause();
                        refreshPlayerUi();
                    }
                }
                @Override public void onError(String err) {
                    player.pause();
                    refreshPlayerUi();
                }
            });
        } else {
            player.pause();
            refreshPlayerUi();
        }
    }

    private void prev() {
        if (current == null) return;
        if (!cuedOnly && player.positionMs() > 3000) {
            player.seekTo(0);
            return;
        }
        if (qIndex > 0) {
            qIndex--;
            startCurrent(true);
        } else {
            player.seekTo(0);
        }
    }

    private void onEnded() {
        consecutiveErrors = 0;
        next(true);
    }

    private void onPlayError(String message) {
        consecutiveErrors++;
        // Error pemutaran memuat rincian per client: tampil lebih lama
        // supaya terbaca/ter-screenshot sebelum lagu berikutnya.
        toastLong(message == null || message.isEmpty() ? I18n.t("error") : message);
        if (consecutiveErrors <= 3 && current != null) {
            handler.postDelayed(() -> next(false), 600);
        } else {
            consecutiveErrors = 0;
            refreshPlayerUi();
        }
    }

    private void togglePlay() {
        if (current == null) return;
        if (cuedOnly) {
            cuedOnly = false;
            requestNotifPermission();
            applyPlayerSettings();
            player.play(current.videoId, current.title, current.artist, current.thumbnail);
            refreshPlayerUi();
            return;
        }
        player.toggle();
        refreshPlayerUi();
    }

    private void persistQueue() {
        try {
            JSONObject o = new JSONObject();
            JSONArray q = new JSONArray();
            for (Store.Song s : queue) q.put(s.toJson());
            o.put("queue", q);
            o.put("index", qIndex);
            JSONArray uq = new JSONArray();
            for (Store.Song s : userQueue) uq.put(s.toJson());
            o.put("userQueue", uq);
            o.put("context", queueContext);
            store.queueState = o;
            store.savePartial("qstate");
        } catch (Exception ignored) {}
    }

    private void restoreQueue() {
        queue.clear();
        userQueue.clear();
        qIndex = -1;
        current = null;
        if (store.queueState == null) return;
        JSONArray q = store.queueState.optJSONArray("queue");
        if (q != null) for (int i = 0; i < q.length(); i++) {
            JSONObject o = q.optJSONObject(i);
            if (o != null) queue.add(Store.Song.fromJson(o));
        }
        JSONArray uq = store.queueState.optJSONArray("userQueue");
        if (uq != null) for (int i = 0; i < uq.length(); i++) {
            JSONObject o = uq.optJSONObject(i);
            if (o != null) userQueue.add(Store.Song.fromJson(o));
        }
        qIndex = store.queueState.optInt("index", queue.isEmpty() ? -1 : 0);
        queueContext = store.queueState.optString("context");
        if (qIndex >= 0 && qIndex < queue.size()) {
            current = queue.get(qIndex);
            cuedOnly = true;
        }
    }

    private void requestNotifPermission() {
        if (notifAsked || Build.VERSION.SDK_INT < 33) return;
        notifAsked = true;
        try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 7); }
        catch (Exception ignored) {}
    }

    private void shareSong(Store.Song song) {
        String text = song.title + " — " + song.artist
                + "\nhttps://azusa-music.vercel.app/#/song/" + song.videoId;
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_TEXT, text);
        try { startActivity(Intent.createChooser(intent, I18n.t("share"))); }
        catch (Exception e) { toast(I18n.t("error")); }
    }

    private void downloadSong(final Store.Song song) {
        toast(I18n.t("downloading"));
        JSONObject payload = new JSONObject();
        try { payload.put("videoId", song.videoId); } catch (Exception ignored) {}
        Core.callAsync("downloadStart", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                String progressUrl = data.optString("progressUrl");
                if (progressUrl.isEmpty()) {
                    fallbackDownload(song, "converter tidak memberi progress URL");
                    return;
                }
                pollDownload(song, progressUrl, 0, 0);
            }
            // Converter gagal di tahap mana pun (termasuk timeout di HP)
            // TIDAK boleh mematikan unduhan: jatuh ke fallback stream.
            @Override public void onError(String err) { fallbackDownload(song, err); }
        });
    }

    private void pollDownload(final Store.Song song, final String progressUrl,
                              final int attempt, final int errors) {
        // ~100 detik polling cukup; lewat itu converter dianggap macet.
        if (attempt > 40) {
            fallbackDownload(song, "converter timeout menunggu konversi");
            return;
        }
        JSONObject payload = new JSONObject();
        try { payload.put("progressUrl", progressUrl); } catch (Exception ignored) {}
        Core.callAsync("downloadProgress", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                if (data.optBoolean("failed")) {
                    fallbackDownload(song, "converter gagal: "
                            + data.optString("text"));
                    return;
                }
                if (data.optBoolean("done")) {
                    String url = data.optString("url");
                    if (url.isEmpty()) {
                        fallbackDownload(song, "converter selesai tanpa URL");
                        return;
                    }
                    enqueueDownload(song, url, "mp3", null);
                    return;
                }
                if (attempt % 4 == 0) {
                    int progress = data.optInt("progress", -1);
                    toast(I18n.t("downloading") + (progress >= 0
                            ? " " + Math.min(100, progress / 10) + "%" : ""));
                }
                handler.postDelayed(
                        () -> pollDownload(song, progressUrl, attempt + 1, 0),
                        2500);
            }
            @Override public void onError(String err) {
                if (errors >= 7) { fallbackDownload(song, err); return; }
                handler.postDelayed(
                        () -> pollDownload(song, progressUrl, attempt + 1,
                                errors + 1),
                        2500);
            }
        });
    }

    /** Fallback: unduh audio stream langsung lewat jalur resolve yang
     *  sama dengan pemutaran (PO token + fallback proxy di core), jadi
     *  unduhan tidak bergantung pada converter loader.to. */
    private void fallbackDownload(final Store.Song song,
                                  final String converterError) {
        toast(I18n.t("downloading"));
        final JSONObject payload = new JSONObject();
        try {
            payload.put("videoId", song.videoId);
            payload.put("hq", true);
            String token = store.accessToken();
            if (!token.isEmpty()) payload.put("accessToken", token);
            String raw = getSharedPreferences("azusa", Context.MODE_PRIVATE)
                    .getString("visitor", "");
            if (raw != null && !raw.isEmpty()) {
                payload.put("visitor", new JSONObject(raw));
            }
        } catch (Exception ignored) {}
        PoTokenManager.get(this).request(song.videoId,
                new PoTokenManager.Callback() {
            @Override public void onResult(JSONObject pot, String error) {
                try {
                    if (pot != null) {
                        payload.put("poTokenPlayer", pot.optString("player"));
                        payload.put("poTokenStream", pot.optString("stream"));
                        payload.put("poVisitorData",
                                pot.optString("visitorData"));
                    } else if (error != null && !error.isEmpty()) {
                        payload.put("poError", error);
                    }
                } catch (Exception ignored) {}
                Core.callAsync("stream", payload, new Core.Callback() {
                    @Override public void onOk(JSONObject data) {
                        String url = data.optString("url");
                        if (url.isEmpty()) {
                            toast("Unduh gagal: " + converterError
                                    + " | fallback stream kosong");
                            return;
                        }
                        String mime = data.optString("mimeType");
                        String ext = mime.contains("webm") ? "webm" : "m4a";
                        enqueueDownload(song, url, ext,
                                data.optJSONObject("headers"));
                    }
                    @Override public void onError(String err) {
                        toast("Unduh gagal: " + converterError
                                + " | fallback: " + err);
                    }
                });
            }
        });
    }

    private void enqueueDownload(Store.Song song, String url, String ext,
                                 JSONObject headers) {
        try {
            String name = (song.artist.isEmpty() ? "" : song.artist + " - ")
                    + song.title + "." + ext;
            name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            if (headers != null) {
                java.util.Iterator<String> keys = headers.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    String value = headers.optString(key, "");
                    if (!value.isEmpty()) request.addRequestHeader(key, value);
                }
            }
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            // Subfolder yang sama dengan yang di-scan tab Unduhan.
            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, "Azusa Music/" + name);
            DownloadManager dm =
                    (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            long id = dm != null ? dm.enqueue(request) : -1;
            Store.Downloaded d = new Store.Downloaded();
            d.title = song.title;
            d.artist = song.artist;
            d.videoId = song.videoId;
            d.thumbnail = song.thumbnail;
            d.fileName = name;
            d.downloadId = id;
            d.addedAt = System.currentTimeMillis();
            store.addDownloaded(d);
            toast(I18n.t("download_done"));
        } catch (Exception e) {
            toast("Unduh gagal di tahap menyimpan file: " + e.getMessage());
        }
    }

    // ================= Miniplayer =================
    private LinearLayout buildMiniPlayer() {
        // #miniplayer mobile: kartu melayang h60, left/right 8, radius12,
        // bg color-mix(--player-accent 42%, --elevated), border teks 10%,
        // padding 0 6 0 8, progress absolut bottom4 left/right12 h2.5.
        LinearLayout wrap = Ui.col(this);
        wrap.setBackgroundColor(Ui.BG);
        wrap.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        FrameLayout card = new FrameLayout(this);
        miniCard = card;
        card.setBackground(Ui.miniGradient(this, 0xFF505050));
        card.setElevation(Ui.dp(this, 10)); // 0 10px 28px rgba(0,0,0,.32)
        card.setLayoutParams(Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, Ui.PLAYER_H)));

        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 6), 0);
        miniCover = Ui.cover(this, "", 44, false);
        miniCover.setRadiusDp(6);
        miniCover.setOnBitmapLoaded(() -> applyMiniTint());
        row.addView(miniCover, Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44)));
        LinearLayout texts = Ui.col(this);
        miniTitle = Ui.ellipsize(Ui.text(this, "", 13.5f, Ui.TEXT, true), 1);
        miniArtist = Ui.ellipsize(Ui.text(this, "", 12, Ui.alpha(Ui.TEXT, 0.72f), false), 1);
        texts.addView(miniTitle);
        texts.addView(miniArtist, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 1), 0, 0));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 10);
        row.addView(texts, tp);
        FrameLayout heartBtn = Ui.iconButton(this, "heart", 22, Ui.TEXT, v -> {
            if (current == null) return;
            boolean now = store.toggleFavorite(current);
            toastFav(now);
            refreshPlayerUi();
        });
        miniHeartIcon = (Ui.Icon) heartBtn.getChildAt(0);
        row.addView(heartBtn);
        // .play-circle mobile: 44 transparan, ikon 24 warna teks
        FrameLayout playBtn = Ui.iconButton(this, "play", 24, Ui.TEXT, v -> togglePlay());
        miniPlayIcon = (Ui.Icon) playBtn.getChildAt(0);
        // Indikator loading seketika saat tap: spinner menimpa ikon
        // play selama resolve/buffering.
        miniSpinner = new ProgressBar(this);
        miniSpinner.setVisibility(View.GONE);
        FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(
                Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER);
        playBtn.addView(miniSpinner, sp);
        row.addView(playBtn);
        FrameLayout nextBtn = Ui.iconButton(this, "next", 22, Ui.TEXT, v -> next(false));
        nextBtn.setLayoutParams(Ui.lp(Ui.dp(this, 36), Ui.dp(this, Ui.TOUCH)));
        row.addView(nextBtn);
        card.addView(row, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // .pb-seek absolut: left/right 12, bottom 4, bar h2.5 track teks22% fill teks
        FrameLayout progressTrack = new FrameLayout(this);
        progressTrack.setBackground(Ui.round(Ui.alpha(Ui.TEXT, 0.22f), 2, this));
        miniProgressFill = new View(this);
        miniProgressFill.setBackground(Ui.round(Ui.TEXT, 2, this));
        progressTrack.addView(miniProgressFill, new FrameLayout.LayoutParams(
                0, Math.max(2, Ui.dp(this, 2.5f))));
        FrameLayout.LayoutParams ptp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, Ui.dp(this, 2.5f)),
                Gravity.BOTTOM);
        ptp.leftMargin = Ui.dp(this, 12);
        ptp.rightMargin = Ui.dp(this, 12);
        ptp.bottomMargin = Ui.dp(this, 4);
        card.addView(progressTrack, ptp);
        card.setOnClickListener(v -> openNowPlaying());
        wrap.addView(card);
        wrap.setVisibility(View.GONE);
        return wrap;
    }

    /** Tint miniplayer dari warna dominan cover: overlay .62 + sheen
     *  linear-gradient(0deg, rgba(accent,0), rgba(accent,.20)). */
    private void applyMiniTint() {
        if (miniCard == null || miniCover == null) return;
        int accent = miniCover.averageColor(0xFF505050);
        miniCard.setBackground(Ui.miniGradient(this, accent));
    }

    private void refreshPlayerUi() {
        if (miniPlayer == null) return;
        if (current == null) {
            miniPlayer.setVisibility(View.GONE);
            return;
        }
        miniPlayer.setVisibility(View.VISIBLE);
        miniTitle.setText(current.title);
        miniArtist.setText(current.artist);
        miniCover.load(current.thumbnail);
        applyMiniTint();
        boolean loading = !cuedOnly && player.isLoading();
        if (miniSpinner != null) {
            miniSpinner.setVisibility(loading ? View.VISIBLE : View.GONE);
        }
        if (miniPlayIcon != null) {
            miniPlayIcon.setVisibility(loading ? View.INVISIBLE : View.VISIBLE);
        }
        boolean playing = !cuedOnly && (player.isPlaying() || loading);
        // Ikon play/pause diganti dengan membuat ulang drawable via tag nama:
        replaceIcon(miniPlayIcon, playing ? "pause" : "play", Ui.TEXT);
        boolean fav = store.isFavorite(current.videoId);
        replaceIcon(miniHeartIcon, fav ? "heart_fill" : "heart", fav ? Ui.ACCENT : Ui.TEXT);
        if (nowPlayingLayer != null) {
            if (npPlayIcon != null) replaceIcon(npPlayIcon, playing ? "pause" : "play", 0xFF111111);
            if (npHeartIcon != null)
                replaceIcon(npHeartIcon, fav ? "heart_fill" : "heart",
                        fav ? Ui.ACCENT : Ui.alpha(Color.WHITE, 0.82f));
        }
    }

    /** Ganti ikon di tempat (parent & layout dipertahankan). */
    private void replaceIcon(Ui.Icon old, String name, int color) {
        if (old == null || old.getParent() == null) return;
        String tag = name + ":" + color;
        if (tag.equals(old.getTag())) return; // sudah ikon yang benar
        // (tag dipasang ke ikon segar di bawah)
        ViewGroup parent = (ViewGroup) old.getParent();
        int idx = parent.indexOfChild(old);
        ViewGroup.LayoutParams lp = old.getLayoutParams();
        Ui.Icon fresh = new Ui.Icon(this, name, color);
        fresh.setTag(tag);
        fresh.setVisibility(old.getVisibility());
        parent.removeView(old);
        parent.addView(fresh, idx, lp);
        if (old == miniPlayIcon) miniPlayIcon = fresh;
        else if (old == miniHeartIcon) miniHeartIcon = fresh;
        else if (old == npPlayIcon) npPlayIcon = fresh;
        else if (old == npHeartIcon) npHeartIcon = fresh;
        else if (old == npShuffleIcon) npShuffleIcon = fresh;
        else if (old == npRepeatIcon) npRepeatIcon = fresh;
    }

    // ================= Now Playing =================
    private void openNowPlaying() {
        if (current == null) return;
        if (nowPlayingLayer != null) { rebuildNowPlaying(); return; }
        npTab = "song";
        nowPlayingLayer = buildNowPlaying();
        root.addView(nowPlayingLayer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ensureLyrics();
    }

    private void closeNowPlaying() {
        if (nowPlayingLayer != null && nowPlayingLayer.getParent() == root) {
            root.removeView(nowPlayingLayer);
        }
        nowPlayingLayer = null;
        npSeek = null;
        lyricsBox = null;
        lyricsScroll = null;
    }

    private void rebuildNowPlaying() {
        if (nowPlayingLayer == null) return;
        View fresh = buildNowPlaying();
        int idx = root.indexOfChild(nowPlayingLayer);
        root.removeView(nowPlayingLayer);
        nowPlayingLayer = fresh;
        root.addView(fresh, idx, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        refreshPlayerUi();
        if ("lyrics".equals(npTab) || "song".equals(npTab)) ensureLyrics();
    }

    private View buildNowPlaying() {
        // #nowplaying: linear-gradient(180deg, rgba(np-accent,.55),
        // rgba(18,18,18,.9) 55%, #121212) + #np-bg cover blur(80px)
        // brightness(.3) saturate(1.3) scale(1.45) opacity .55 +
        // overlay linear-gradient(180deg, rgba(0,0,0,.3), .45 40%, .7).
        FrameLayout frame = new FrameLayout(this);
        npFrame = frame;
        frame.setBackground(Ui.npGradient(this, 0xFF1E1E1E));
        npBlurCover = new Ui.Cover(this);
        npBlurCover.setRadiusDp(0);
        npBlurCover.setAlpha(0.55f);
        npBlurCover.setScaleX(1.45f);
        npBlurCover.setScaleY(1.45f);
        // brightness(.3) + saturate(1.3) ala filter CSS.
        android.graphics.ColorMatrix sat = new android.graphics.ColorMatrix();
        sat.setSaturation(1.3f);
        android.graphics.ColorMatrix bright = new android.graphics.ColorMatrix(
                new float[]{0.3f, 0, 0, 0, 0, 0, 0.3f, 0, 0, 0,
                        0, 0, 0.3f, 0, 0, 0, 0, 0, 1f, 0});
        bright.preConcat(sat);
        npBlurCover.setLayerType(View.LAYER_TYPE_HARDWARE,
                new android.graphics.Paint());
        // ColorFilter dipasang lewat paint layer di bawah (API apa pun);
        // blur RenderEffect hanya API 31+, di bawahnya cover kecil yang
        // di-scale besar sudah cukup lembut.
        android.graphics.Paint layerPaint = new android.graphics.Paint();
        layerPaint.setColorFilter(new android.graphics.ColorMatrixColorFilter(bright));
        npBlurCover.setLayerType(View.LAYER_TYPE_HARDWARE, layerPaint);
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            float blurPx = Ui.dp(this, 80);
            npBlurCover.setRenderEffect(android.graphics.RenderEffect
                    .createBlurEffect(blurPx, blurPx,
                            android.graphics.Shader.TileMode.CLAMP));
        }
        npBlurCover.setOnBitmapLoaded(() -> applyNpTint());
        npBlurCover.load(current.thumbnail);
        frame.addView(npBlurCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        View npOverlay = new View(this);
        npOverlay.setBackground(Ui.npBlurOverlay(this));
        frame.addView(npOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout col = Ui.col(this);
        col.setPadding(Ui.dp(this, 18), Ui.dp(this, 2), Ui.dp(this, 18), Ui.dp(this, 10));
        // .np-handle 42x5 putih 35%
        View handle = new View(this);
        handle.setBackground(Ui.round(0x59FFFFFF, 99, this));
        LinearLayout.LayoutParams hp = Ui.lp(Ui.dp(this, 42), Ui.dp(this, 5));
        hp.gravity = Gravity.CENTER_HORIZONTAL;
        hp.topMargin = Ui.dp(this, 4);
        hp.bottomMargin = Ui.dp(this, 2);
        col.addView(handle, hp);

        LinearLayout top = Ui.row(this);
        FrameLayout closeBtn = Ui.iconButton(this, "chevron_down", 20, Color.WHITE,
                v -> closeNowPlaying());
        closeBtn.setLayoutParams(Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        closeBtn.setBackground(Ui.round(0x66000000, 999, this)); // rgba(0,0,0,.4)
        top.addView(closeBtn);
        TextView title = Ui.heading(this, (queueContext.isEmpty()
                ? I18n.t("now_playing") : queueContext).toUpperCase(Locale.US),
                11, 0xB3FFFFFF, 0.18f); // .np-caption ls2.5px putih .7
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        top.addView(title, tp);
        FrameLayout sleepBtn = Ui.iconButton(this, "clock", 20,
                sleepAtMs > 0 ? Ui.ACCENT : Color.WHITE, v -> showSleepTimer());
        sleepBtn.setLayoutParams(Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36)));
        sleepBtn.setBackground(Ui.round(0x66000000, 999, this));
        top.addView(sleepBtn);
        col.addView(top);

        // Tab Lagu/Lirik/Antrean/Terkait
        LinearLayout tabs = Ui.row(this);
        tabs.setGravity(Gravity.CENTER);
        tabs.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 2));
        String queueLabel = userQueue.isEmpty() ? I18n.t("queue")
                : fmt("queue_badge_fmt", userQueue.size());
        String[][] tabDefs = {
                {"song", I18n.t("song_tab")}, {"lyrics", I18n.t("lyrics")},
                {"queue", queueLabel}, {"related", I18n.t("related")}};
        for (final String[] td : tabDefs) {
            boolean on = td[0].equals(npTab);
            // .np-tab: pad8/12, 12px/700, bg putih14% teks putih.78; aktif putih/#111
            TextView chip = Ui.text(this, td[1], 12, on ? 0xFF111111 : 0xC7FFFFFF, true);
            chip.setGravity(Gravity.CENTER);
            chip.setBackground(Ui.round(on ? Color.WHITE : 0x24FFFFFF, 999, this));
            chip.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
            chip.setMinHeight(Ui.dp(this, 40));
            chip.setOnClickListener(v -> {
                npTab = td[0];
                rebuildNowPlaying();
            });
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Ui.dp(this, 6);
            tabs.addView(chip, p);
        }
        col.addView(tabs);

        LinearLayout body = Ui.col(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body.setPadding(0, Ui.dp(this, 4), 0, 0); // .np-pane padding 4/0
        scroll.addView(body);
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sp.weight = 1;
        col.addView(scroll, sp);
        if ("lyrics".equals(npTab)) {
            lyricsScroll = scroll;
            buildLyricsTab(body);
        } else if ("queue".equals(npTab)) {
            buildQueueTab(body);
        } else if ("related".equals(npTab)) {
            buildRelatedTab(body);
        } else {
            buildSongTab(body);
        }
        frame.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        applyNpTint();
        return frame;
    }

    /** #nowplaying .pill-btn: teks putih, border putih34%, bg putih10%. */
    private void styleNpPill(TextView pill) {
        pill.setTextColor(Color.WHITE);
        pill.setBackground(Ui.roundStroke(0x1AFFFFFF, 0x57FFFFFF, 999, this));
    }

    /** Latar NP: rgba(np-accent,.55) -> rgba(18,18,18,.9) 55% -> #121212.
     *  np-accent dari warna dominan cover (coverAccentVar web). */
    private void applyNpTint() {
        if (npFrame == null) return;
        Ui.Cover src = npBlurCover != null ? npBlurCover : npCover;
        int accent = src == null ? 0xFF1E1E1E : src.averageColor(0xFF1E1E1E);
        npFrame.setBackground(Ui.npGradient(this, accent));
    }

    private int darken(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[2] = Math.min(hsv[2], 0.35f);
        return Color.HSVToColor(hsv);
    }

    private void buildSongTab(LinearLayout body) {
        // .np-art-wrap mobile: min(84vw,46vh) maks420
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        int artSize = Math.min(Math.round(dm.widthPixels * 0.84f),
                Math.min(Math.round(dm.heightPixels * 0.46f), Ui.dp(this, 420)));
        npCover = new Ui.Cover(this);
        npCover.setRadiusDp(12);
        npCover.setElevation(Ui.dp(this, 24)); // drop-shadow 0 28px 50px rgba(0,0,0,.55)
        npCover.setOnBitmapLoaded(() -> applyNpTint());
        npCover.load(current.thumbnail);
        LinearLayout.LayoutParams cp = Ui.lp(artSize, artSize);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(npCover, cp);

        npTitle = Ui.ellipsize(Ui.heading(this, current.title, 22, Color.WHITE, -0.03f), 2);
        npTitle.setGravity(Gravity.CENTER);
        npTitle.setLineSpacing(0, 1.22f);
        body.addView(npTitle, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 4), Ui.dp(this, 18), Ui.dp(this, 4), 0));
        npArtist = Ui.ellipsize(Ui.textW(this, current.artist, 15, 0xB8FFFFFF, 500), 1);
        npArtist.setGravity(Gravity.CENTER);
        body.addView(npArtist, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 8), Ui.dp(this, 5), Ui.dp(this, 8), Ui.dp(this, 14)));

        npSeek = new SeekBar(this);
        npSeek.setMax(1000);
        npSeek.getProgressDrawable().setTint(Ui.ACCENT);
        npSeek.getThumb().setTint(Color.WHITE);
        npSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && npPos != null) {
                    long dur = player.durationMs();
                    if (dur > 0) npPos.setText(Ui.fmtTime(dur * progress / 1000));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { npSeeking = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                npSeeking = false;
                long dur = player.durationMs();
                if (dur > 0 && !cuedOnly) player.seekTo(dur * sb.getProgress() / 1000);
            }
        });
        body.addView(npSeek, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout times = Ui.row(this);
        npPos = Ui.text(this, "0:00", 11.5f, 0xA6FFFFFF, false);
        npDur = Ui.text(this, current.duration.isEmpty() ? "0:00" : current.duration,
                11.5f, 0xA6FFFFFF, false);
        npDur.setGravity(Gravity.END);
        times.addView(npPos, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) npPos.getLayoutParams()).weight = 1;
        times.addView(npDur, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) npDur.getLayoutParams()).weight = 1;
        body.addView(times);

        // Kontrol: acak / prev / play besar / next / ulang
        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER);
        FrameLayout shuffleBtn = Ui.iconButton(this, "shuffle", 20,
                store.shuffle ? Ui.ACCENT : 0xD1FFFFFF, v -> {
                    store.shuffle = !store.shuffle;
                    store.save();
                    store.pushSettings();
                    toast(I18n.t(store.shuffle ? "shuffle_on" : "shuffle_off"));
                    rebuildNowPlaying();
                });
        npShuffleIcon = (Ui.Icon) shuffleBtn.getChildAt(0);
        controls.addView(shuffleBtn);
        controls.addView(Ui.iconButton(this, "prev", 28, Color.WHITE, v -> prev()));
        FrameLayout playBtn = new FrameLayout(this);
        playBtn.setBackground(Ui.round(Color.WHITE, 999, this)); // .play-big putih/#111
        LinearLayout.LayoutParams pbp = Ui.lp(Ui.dp(this, 68), Ui.dp(this, 68));
        pbp.leftMargin = Ui.dp(this, 16);
        pbp.rightMargin = Ui.dp(this, 16);
        playBtn.setLayoutParams(pbp);
        boolean playing = !cuedOnly && player.isPlaying();
        npPlayIcon = Ui.icon(this, playing ? "pause" : "play", 26, 0xFF111111);
        playBtn.addView(npPlayIcon, new FrameLayout.LayoutParams(
                Ui.dp(this, 26), Ui.dp(this, 26), Gravity.CENTER));
        playBtn.setOnClickListener(v -> togglePlay());
        controls.addView(playBtn);
        controls.addView(Ui.iconButton(this, "next", 28, Color.WHITE, v -> next(false)));
        FrameLayout repeatBtn = Ui.iconButton(this, "repeat", 20,
                store.repeat > 0 ? Ui.ACCENT : 0xD1FFFFFF, v -> {
                    store.repeat = (store.repeat + 1) % 3;
                    store.save();
                    store.pushSettings();
                    toast(I18n.t(store.repeat == 0 ? "repeat_off"
                            : store.repeat == 1 ? "repeat_all" : "repeat_one"));
                    rebuildNowPlaying();
                });
        npRepeatIcon = (Ui.Icon) repeatBtn.getChildAt(0);
        // Lencana "1" untuk ulang satu
        if (store.repeat == 2) {
            TextView badge = Ui.text(this, "1", 10, Ui.ACCENT, true);
            badge.setGravity(Gravity.CENTER);
            repeatBtn.addView(badge, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        controls.addView(repeatBtn);
        body.addView(controls, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, Ui.dp(this, 14)));

        // Pill Favorit / Playlist / Lainnya
        LinearLayout pills = Ui.row(this);
        pills.setGravity(Gravity.CENTER);
        boolean fav = store.isFavorite(current.videoId);
        FrameLayout heartBtn = Ui.iconButton(this, fav ? "heart_fill" : "heart", 22,
                fav ? Ui.ACCENT : 0xD1FFFFFF, v -> {
                    boolean now = store.toggleFavorite(current);
                    toastFav(now);
                    refreshPlayerUi();
                });
        npHeartIcon = (Ui.Icon) heartBtn.getChildAt(0);
        pills.addView(heartBtn);
        TextView favLabel = Ui.text(this, I18n.t(fav ? "favorited" : "favorite"), 13, Color.WHITE, true);
        pills.addView(favLabel);
        TextView playlistPill = Ui.pill(this, I18n.t("add_to_playlist"), false,
                v -> showAddToPlaylist(current));
        styleNpPill(playlistPill);
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.leftMargin = Ui.dp(this, 14);
        pills.addView(playlistPill, pp);
        TextView morePill = Ui.pill(this, I18n.t("more"), false, v -> showNpMoreMenu());
        styleNpPill(morePill);
        LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.leftMargin = Ui.dp(this, 10);
        pills.addView(morePill, mp);
        body.addView(pills);

        // Volume kecil
        LinearLayout volRow = Ui.row(this);
        volRow.setVisibility(View.GONE); // .np-volume display:none di mobile
        volRow.setPadding(0, Ui.dp(this, 16), 0, 0);
        volRow.addView(Ui.text(this, I18n.t("volume"), 12, Ui.MUTED, true));
        SeekBar vol = new SeekBar(this);
        vol.setMax(100);
        vol.setProgress(Math.round(store.volume * 100));
        vol.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                store.volume = progress / 100f;
                player.setVolume(store.volume);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                store.save();
                store.pushSettings();
            }
        });
        LinearLayout.LayoutParams vp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        vp.weight = 1;
        vp.leftMargin = Ui.dp(this, 12);
        volRow.addView(vol, vp);
        body.addView(volRow);

        // Pratinjau lirik aktif
        npLyricPreview = Ui.textW(this, "", 12.5f, 0xC7FFFFFF, 600);
        npLyricPreview.setGravity(Gravity.CENTER);
        npLyricPreview.setMinHeight(Ui.dp(this, 16));
        npLyricPreview.setPadding(0, Ui.dp(this, 14), 0, 0);
        npLyricPreview.setOnClickListener(v -> {
            npTab = "lyrics";
            rebuildNowPlaying();
        });
        body.addView(npLyricPreview, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void showNpMoreMenu() {
        if (current == null) return;
        final Store.Song song = current;
        List<MenuEntry> entries = new ArrayList<MenuEntry>();
        entries.add(new MenuEntry(I18n.t("download"), () -> downloadSong(song)));
        entries.add(new MenuEntry(I18n.t("share"), () -> shareSong(song)));
        if (!song.artistBrowseId.isEmpty() || !song.artist.isEmpty()) {
            entries.add(new MenuEntry(I18n.t("go_to_artist"), () -> goToArtist(song)));
        }
        entries.add(new MenuEntry(I18n.t(store.autoplay ? "autoplay_on" : "autoplay_off"), () -> {
            store.autoplay = !store.autoplay;
            store.save();
            store.pushSettings();
            toast(I18n.t(store.autoplay ? "autoplay_on" : "autoplay_off"));
        }));
        entries.add(new MenuEntry(I18n.t("speed") + " · " + formatSpeed(store.speed) + "×", () -> {
            float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
            int idx = 2;
            for (int i = 0; i < speeds.length; i++)
                if (Math.abs(speeds[i] - store.speed) < 0.01f) idx = i;
            store.speed = speeds[(idx + 1) % speeds.length];
            store.save();
            store.pushSettings();
            player.setSpeed(store.speed);
            toast(I18n.t("speed") + ": " + formatSpeed(store.speed) + "×");
        }));
        entries.add(new MenuEntry(I18n.t(store.ytHq ? "quality_max" : "quality_ytm"), () -> {
            store.ytHq = !store.ytHq;
            store.save();
            applyPlayerSettings();
            toast(I18n.t(store.ytHq ? "quality_max" : "quality_ytm"));
            // Terapkan langsung: resolve ulang stream lagu ini di posisi sama.
            if (current != null && !cuedOnly) {
                player.playAt(current.videoId, current.title, current.artist,
                        current.thumbnail, player.positionMs(), player.isPlaying());
            }
        }));
        entries.add(new MenuEntry(store.sbOn ? I18n.t("sponsorblock_on") : "SponsorBlock", () -> {
            store.sbOn = !store.sbOn;
            store.save();
            store.pushSettings();
            applyPlayerSettings();
            toast(I18n.t(store.sbOn ? "sponsorblock_on" : "sponsorblock_off"));
        }));
        showMenuDialog(song.title, entries);
    }

    private String formatSpeed(float speed) {
        if (speed == Math.round(speed)) return String.valueOf(Math.round(speed));
        String s = String.format(Locale.US, "%.2f", speed);
        while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private void showSleepTimer() {
        boolean active = sleepAtMs > System.currentTimeMillis();
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 24), Ui.dp(this, 12), Ui.dp(this, 24), Ui.dp(this, 8));
        wrap.addView(Ui.text(this,
                I18n.t(active ? "sleep_active_hint" : "sleep_hint"), 14, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 14)));
        final AlertDialog[] holder = new AlertDialog[1];
        LinearLayout presets = Ui.row(this);
        for (final int minutes : new int[]{15, 30, 45, 60}) {
            TextView chip = Ui.chip(this, minutes + " " + I18n.t("minutes"), false, v -> {
                startSleepTimer(minutes);
                if (holder[0] != null) holder[0].dismiss();
            });
            LinearLayout.LayoutParams cp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.rightMargin = Ui.dp(this, 8);
            presets.addView(chip, cp);
        }
        wrap.addView(presets);
        wrap.addView(fieldLabel(I18n.t("custom_minutes")),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, 0));
        final EditText custom = input(I18n.t("custom_minutes_hint"), false);
        custom.setInputType(InputType.TYPE_CLASS_NUMBER);
        wrap.addView(custom);
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.END);
        TextView cancelBtn = Ui.pill(this,
                I18n.t(active ? "cancel_timer" : "close"), false, v -> {
            if (active) startSleepTimer(0);
            if (holder[0] != null) holder[0].dismiss();
        });
        actions.addView(cancelBtn);
        TextView startBtn = Ui.pill(this, I18n.t("start"), true, v -> {
            int minutes;
            try {
                minutes = Integer.parseInt(custom.getText().toString().trim());
            } catch (Exception e) {
                return;
            }
            if (minutes < 0 || minutes > 240) return;
            startSleepTimer(minutes);
            if (holder[0] != null) holder[0].dismiss();
        });
        LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.leftMargin = Ui.dp(this, 10);
        actions.addView(startBtn, sp);
        wrap.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, Ui.dp(this, 4)));
        holder[0] = styleDialog(dialogBuilder()
                .setTitle(I18n.t("sleep_timer"))
                .setView(wrap)
                .create());
        holder[0].show();
    }

    private void startSleepTimer(int minutes) {
        if (minutes > 0) {
            sleepAtMs = System.currentTimeMillis() + minutes * 60000L;
            toast(fmt("sleep_in_fmt", minutes));
        } else {
            sleepAtMs = 0;
            toast(I18n.t("sleep_cancelled"));
        }
        if (nowPlayingLayer != null) rebuildNowPlaying();
    }

    // ---- Lirik ----
    private void ensureLyrics() {
        if (current == null) return;
        if (lyricsData != null && current.videoId.equals(lyricsForVideoId)) {
            renderLyrics();
            return;
        }
        final Store.Song song = current;
        JSONObject payload = new JSONObject();
        try {
            payload.put("title", song.title);
            payload.put("artist", song.artist);
            payload.put("duration", parseDurationMs(song.duration) / 1000);
            payload.put("browseId", lyricsBrowseId);
        } catch (Exception ignored) {}
        Core.callAsync("lyrics", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                if (current == null || !song.videoId.equals(current.videoId)) return;
                lyricsData = data;
                lyricsForVideoId = song.videoId;
                renderLyrics();
            }
            @Override public void onError(String err) {
                if (current == null || !song.videoId.equals(current.videoId)) return;
                lyricsData = new JSONObject();
                lyricsForVideoId = song.videoId;
                renderLyrics();
            }
        });
        // browseId lirik mungkin belum ada; ambil dari next bila perlu.
        if (lyricsBrowseId.isEmpty()) fetchRadio(song, false);
    }

    private void buildLyricsTab(LinearLayout body) {
        // #np-lyrics: linear-gradient(180deg, rgba(0,0,0,.15),
        // rgba(0,0,0,.42)) radius 12
        body.setBackground(Ui.lyricsGradient(this));
        lyricsBox = Ui.col(this);
        // #lyrics-container padding 28vh 16; pane gradien hitam .15->.42 radius12
        int vh = Math.round(getResources().getDisplayMetrics().heightPixels * 0.28f);
        lyricsBox.setPadding(Ui.dp(this, 16), vh, Ui.dp(this, 16), vh);
        body.addView(lyricsBox);
        if (lyricsData == null || !current.videoId.equals(lyricsForVideoId)) {
            lyricsBox.addView(loadingView());
        } else {
            renderLyricsInto(lyricsBox);
        }
    }

    private void renderLyrics() {
        if (lyricsBox != null && nowPlayingLayer != null && "lyrics".equals(npTab)) {
            lyricsBox.removeAllViews();
            renderLyricsInto(lyricsBox);
        }
    }

    private void renderLyricsInto(LinearLayout box) {
        lyricLines.clear();
        lyricTimes.clear();
        activeLyric = -1;
        if (lyricsData == null) {
            box.addView(loadingView());
            return;
        }
        String plain = lyricsData.optString("plain");
        // Baris tersinkron sudah di-parse core Rust (lines:[{t,text}]).
        JSONArray lines = lyricsData.optJSONArray("lines");
        if (lines != null && lines.length() > 0) {
            buildLyricLines(lines);
            if (!lyricLines.isEmpty()) {
                for (int i = 0; i < lyricLines.size(); i++) {
                    final long time = lyricTimes.get(i);
                    TextView line = lyricLines.get(i);
                    line.setOnClickListener(v -> {
                        if (!cuedOnly) player.seekTo(time);
                    });
                    box.addView(line);
                }
                String source = lyricsData.optString("source");
                if (!source.isEmpty()) {
                    TextView src = Ui.text(this, source, 11, 0x66FFFFFF, false);
                    src.setGravity(Gravity.CENTER);
                    box.addView(src, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
                }
                updateActiveLyric(true);
                return;
            }
        }
        if (!plain.isEmpty()) {
            TextView t = Ui.textW(this, plain, 17, 0xEBFFFFFF, 500);
            t.setLineSpacing(0, 1.9f);
            box.addView(t);
            String source = lyricsData.optString("source");
            if (!source.isEmpty()) {
                box.addView(Ui.text(this, source, 12, Ui.MUTED, false),
                        Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
            }
            return;
        }
        box.addView(emptyView("mic", I18n.t("empty_lyrics_title"), "",
                    I18n.t("retry"), () -> {
                        lyricsData = null;
                        lyricsForVideoId = "";
                        if (lyricsBox != null) {
                            lyricsBox.removeAllViews();
                            lyricsBox.addView(loadingView());
                        }
                        ensureLyrics();
                    }));
    }

    /** Render baris lirik hasil parse core Rust; Java hanya tampilan. */
    private void buildLyricLines(JSONArray lines) {
        for (int i = 0; i < lines.length(); i++) {
            JSONObject line = lines.optJSONObject(i);
            if (line == null) continue;
            String text = line.optString("text");
            if (text.isEmpty()) text = "♪";
            TextView tv = Ui.heading(this, text, 22, 0x6BFFFFFF, -0.02f); // putih42%
            tv.setLineSpacing(0, 1.35f);
            tv.setPadding(Ui.dp(this, 4), Ui.dp(this, 9), Ui.dp(this, 4), Ui.dp(this, 9));
            lyricTimes.add(line.optLong("t"));
            lyricLines.add(tv);
        }
    }

    private void updateActiveLyric(boolean force) {
        if (lyricLines.isEmpty() || cuedOnly) return;
        long pos = player.positionMs();
        int idx = -1;
        for (int i = 0; i < lyricTimes.size(); i++) {
            if (lyricTimes.get(i) <= pos) idx = i;
            else break;
        }
        if (idx == activeLyric && !force) return;
        activeLyric = idx;
        for (int i = 0; i < lyricLines.size(); i++) {
            TextView line = lyricLines.get(i);
            // .lyric-line.active putih + translateX(4); .past putih62%; ukuran tetap 22
            line.setTextColor(i == idx ? Color.WHITE : (i < idx ? 0x9EFFFFFF : 0x6BFFFFFF));
            line.setTranslationX(i == idx ? Ui.dp(this, 4) : 0);
        }
        if (npLyricPreview != null && idx >= 0 && idx < lyricLines.size()) {
            npLyricPreview.setText(lyricLines.get(idx).getText());
        }
        if (idx >= 0 && lyricsScroll != null && lyricsBox != null
                && "lyrics".equals(npTab)) {
            final TextView line = lyricLines.get(idx);
            lyricsScroll.post(() -> {
                int y = line.getTop() - lyricsScroll.getHeight() / 3;
                lyricsScroll.smoothScrollTo(0, Math.max(0, y));
            });
        }
    }

    /** .q-head mobile: 11px/800 uppercase ls.03em padding 14/6/6, putih.65 di NP. */
    private TextView qHead(String title) {
        TextView t = Ui.heading(this, title.toUpperCase(Locale.US), 11, 0xA6FFFFFF, 0.03f);
        t.setPadding(Ui.dp(this, 6), Ui.dp(this, 14), Ui.dp(this, 6), Ui.dp(this, 6));
        return t;
    }

    // ---- Antrean ----
    private void buildQueueTab(LinearLayout body) {
        List<Store.Song> upcoming = new ArrayList<Store.Song>();
        for (int i = qIndex + 1; i < queue.size(); i++) upcoming.add(queue.get(i));
        if (current == null && userQueue.isEmpty() && upcoming.isEmpty()) {
            body.addView(emptyView("queue", I18n.t("empty_queue_title"),
                    I18n.t("empty_queue_sub"), null, null));
            return;
        }
        if (!queueContext.isEmpty()) {
            TextView ctx = Ui.textW(this, fmt("playing_from_fmt", queueContext),
                    13, Color.WHITE, 600);
            body.addView(ctx, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 8), 0));
        }
        // .q-note disembunyikan di mobile web.
        body.addView(qHead(I18n.t("now_playing")));
        if (current != null) {
            body.addView(songRow(current, 0, () -> {
                npTab = "song";
                rebuildNowPlaying();
            }));
        }
        if (!userQueue.isEmpty()) {
            LinearLayout head = Ui.row(this);
            TextView t = qHead(fmt("your_queue_fmt", userQueue.size()));
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1;
            head.addView(t, tp);
            TextView clear = Ui.text(this, I18n.t("clear"), 12, Ui.ACCENT, true);
            clear.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            clear.setOnClickListener(v -> {
                userQueue.clear();
                persistQueue();
                toast(I18n.t("queue_cleared"));
                rebuildNowPlaying();
            });
            head.addView(clear);
            body.addView(head);
            for (int i = 0; i < userQueue.size(); i++) {
                final int idx = i;
                final Store.Song s = userQueue.get(i);
                body.addView(songRowMenu(s, i + 1, () -> {
                    userQueue.remove(idx);
                    queue.add(qIndex + 1, s);
                    qIndex++;
                    startCurrent(true);
                }, () -> showSongMenuInQueue(s, idx, () -> rebuildNowPlaying())));
            }
        } else {
            body.addView(qHead(I18n.t("your_queue")));
            body.addView(Ui.text(this, I18n.t("queue_empty_hint"), 13, 0xA6FFFFFF, false),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 10)));
        }
        if (!upcoming.isEmpty()) {
            body.addView(qHead(fmt("from_radio_fmt", upcoming.size())));
            for (int i = 0; i < upcoming.size(); i++) {
                final int target = qIndex + 1 + i;
                body.addView(songRow(upcoming.get(i), 0, () -> {
                    qIndex = target;
                    startCurrent(true);
                }));
            }
        }
    }

    // ---- Terkait ----
    private void buildRelatedTab(final LinearLayout body) {
        if (relatedData != null) {
            JSONArray sections = relatedData.optJSONArray("sections");
            boolean hasItems = false;
            if (sections != null) {
                for (int i = 0; i < sections.length(); i++) {
                    JSONObject sec = sections.optJSONObject(i);
                    JSONArray items = sec == null ? null : sec.optJSONArray("items");
                    if (items != null && items.length() > 0) { hasItems = true; break; }
                }
            }
            if (hasItems) {
                // Tutup NP saat item terkait diklik ditangani onItemClick (detail di bawah NP
                // tidak terlihat), jadi bungkus: klik kartu/baris menutup NP dulu.
                addSections(body, sections);
                return;
            }
            if (sections != null) {
                body.addView(emptyView("note", I18n.t("empty_detail_title"),
                        I18n.t("empty_detail_sub"), I18n.t("retry"),
                        () -> { relatedData = null; rebuildNowPlaying(); }));
                return;
            }
        }
        body.addView(loadingView());
        final Store.Song song = current;
        if (!relatedBrowseId.isEmpty()) {
            JSONObject payload = new JSONObject();
            try { payload.put("browseId", relatedBrowseId); } catch (Exception ignored) {}
            Core.callAsync("related", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    if (current == null || !song.videoId.equals(current.videoId)) return;
                    relatedData = data;
                    if (nowPlayingLayer != null && "related".equals(npTab)) rebuildNowPlaying();
                }
                @Override public void onError(String err) { fetchRelatedRadio(body, song); }
            });
        } else {
            fetchRelatedRadio(body, song);
        }
    }

    private void fetchRelatedRadio(final LinearLayout body, final Store.Song song) {
        JSONObject payload = new JSONObject();
        try { payload.put("videoId", song.videoId); } catch (Exception ignored) {}
        Core.callAsync("next", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                if (current == null || !song.videoId.equals(current.videoId)) return;
                lyricsBrowseId = data.optString("lyricsBrowseId");
                relatedBrowseId = data.optString("relatedBrowseId");
                List<Store.Song> radio = songsFromQueue(data.optJSONArray("queue"));
                JSONObject section = new JSONObject();
                JSONArray items = new JSONArray();
                for (Store.Song s : radio) {
                    JSONObject item = new JSONObject();
                    try {
                        item.put("type", "song"); item.put("videoId", s.videoId);
                        item.put("title", s.title); item.put("subtitle", s.artist);
                        item.put("thumbnail", s.thumbnail);
                    } catch (Exception ignored) {}
                    items.put(item);
                }
                JSONArray sections = new JSONArray();
                try {
                    section.put("title", I18n.t("related"));
                    section.put("items", items);
                    section.put("list", true);
                    sections.put(section);
                    relatedData = new JSONObject();
                    relatedData.put("sections", sections);
                } catch (Exception ignored) {}
                if (nowPlayingLayer != null && "related".equals(npTab)) rebuildNowPlaying();
            }
            @Override public void onError(String err) {
                body.removeAllViews();
                body.addView(errorView(err, () -> rebuildNowPlaying()));
            }
        });
    }

    // ================= Ticker =================
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            handler.postDelayed(this, 500);
            if (sleepAtMs > 0 && System.currentTimeMillis() >= sleepAtMs) {
                sleepAtMs = 0;
                try { player.pause(); } catch (Exception ignored) {}
                toast(I18n.t("sleep_paused"));
                refreshPlayerUi();
            }
            if (current == null || cuedOnly) return;
            long pos = 0, dur = 0;
            try {
                pos = player.positionMs();
                dur = player.durationMs();
            } catch (Exception ignored) {}
            if (miniProgressFill != null && miniPlayer != null
                    && miniPlayer.getVisibility() == View.VISIBLE && dur > 0) {
                ViewGroup parent = (ViewGroup) miniProgressFill.getParent();
                int w = parent == null ? 0 : parent.getWidth();
                FrameLayout.LayoutParams p =
                        (FrameLayout.LayoutParams) miniProgressFill.getLayoutParams();
                p.width = (int) (w * Math.min(1.0, (double) pos / dur));
                miniProgressFill.setLayoutParams(p);
            }
            if (nowPlayingLayer != null) {
                if (npSeek != null && !npSeeking && dur > 0) {
                    npSeek.setProgress((int) (1000 * Math.min(1.0, (double) pos / dur)));
                }
                if (npPos != null && !npSeeking) npPos.setText(Ui.fmtTime(pos));
                if (npDur != null && dur > 0) npDur.setText(Ui.fmtTime(dur));
                if (lyricsData != null && current.videoId.equals(lyricsForVideoId)) {
                    if (lyricLines.isEmpty()) {
                        // baris dari core untuk pratinjau di tab Lagu
                        JSONArray lines = lyricsData.optJSONArray("lines");
                        if (lines != null) buildLyricLines(lines);
                    }
                    updateActiveLyric(false);
                }
            }
        }
    };
}

package id.web.ariardn.azusamusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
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
    private View miniProgressFill;
    private TextView npTitle, npArtist, npPos, npDur, npLyricPreview;
    private Ui.Cover npCover;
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
        root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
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
        col.setBackgroundColor(Ui.BG);
        col.addView(logoMark(84));
        TextView t = Ui.text(this, "Azusa Music", 30, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, 0));
        setRoot(col);
    }

    /** Logo: lingkaran aksen + ikon note hitam. */
    private View logoMark(int sizeDp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackground(Ui.round(Ui.ACCENT, 999, this));
        LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, sizeDp), Ui.dp(this, sizeDp));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        f.setLayoutParams(p);
        Ui.Icon note = Ui.icon(this, "note", sizeDp * 3 / 5, Color.BLACK);
        f.addView(note, new FrameLayout.LayoutParams(Ui.dp(this, sizeDp * 3 / 5),
                Ui.dp(this, sizeDp * 3 / 5), Gravity.CENTER));
        return f;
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
        e.setSingleLine(true);
        e.setBackground(Ui.roundStroke(Ui.CARD, Ui.BORDER, 12, this));
        e.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        e.setMinHeight(Ui.dp(this, 52));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else e.setInputType(InputType.TYPE_CLASS_TEXT);
        return e;
    }

    private void showLogin(final boolean register, String error) {
        inApp = false;
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout col = Ui.col(this);
        int pad = Ui.dp(this, 24);
        col.setPadding(pad, Ui.dp(this, 48), pad, pad);
        scroll.addView(col);

        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.MAIN, 16, this));
        card.setPadding(Ui.dp(this, 24), Ui.dp(this, 28), Ui.dp(this, 24), Ui.dp(this, 28));
        card.addView(logoMark(64));
        TextView title = Ui.text(this, I18n.t("login_title"), 24, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        card.addView(title, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, 0));
        TextView sub = Ui.text(this, I18n.t("login_sub"), 14, Ui.MUTED, false);
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, Ui.dp(this, 24)));

        final TextView errorBox = Ui.text(this, error == null ? "" : error, 13, 0xFFF87171, false);
        errorBox.setBackground(Ui.round(0x33F87171, 8, this));
        errorBox.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        errorBox.setVisibility(error == null || error.isEmpty() ? View.GONE : View.VISIBLE);
        card.addView(errorBox, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        TextView google = Ui.text(this, "G   " + I18n.t("continue_google"), 15, Color.BLACK, true);
        google.setGravity(Gravity.CENTER);
        google.setBackground(Ui.round(Color.WHITE, 999, this));
        google.setMinHeight(Ui.dp(this, 52));
        google.setOnClickListener(v -> startGoogleLogin(errorBox));
        card.addView(google, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));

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
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 20), 0, Ui.dp(this, 20)));

        final EditText nameInput = input(I18n.t("display_name"), false);
        if (register) {
            card.addView(nameInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 12)));
        }
        final EditText emailInput = input(I18n.t("email"), false);
        emailInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        card.addView(emailInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 12)));
        final EditText passInput = input(I18n.t("password"), true);
        card.addView(passInput, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        final TextView submit = Ui.pill(this, register ? I18n.t("register") : I18n.t("login"), true, null);
        submit.setTextSize(16);
        submit.setOnClickListener(v -> {
            String email = emailInput.getText().toString().trim();
            String pass = passInput.getText().toString();
            if (email.isEmpty() || pass.isEmpty()) {
                showError(errorBox, "Email dan password wajib diisi.");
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
        card.addView(submit, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));

        if (!register) {
            TextView forgot = Ui.text(this, I18n.t("forgot_password"), 14, Ui.MUTED, true);
            forgot.setGravity(Gravity.CENTER);
            forgot.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
            forgot.setOnClickListener(v -> {
                String email = emailInput.getText().toString().trim();
                if (email.isEmpty()) { showError(errorBox, "Isi email dulu."); return; }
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
        toggle.setPadding(0, Ui.dp(this, 14), 0, 0);
        toggle.setOnClickListener(v -> showLogin(!register, null));
        card.addView(toggle);

        col.addView(card);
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
            return "Email atau password salah.";
        if (low.contains("already registered") || low.contains("already exists"))
            return "Email sudah terdaftar. Coba masuk.";
        if (low.contains("email not confirmed"))
            return "Email belum dikonfirmasi. Cek inbox kamu.";
        if (low.contains("password"))
            return "Password minimal 6 karakter.";
        return err;
    }

    private void startGoogleLogin(final TextView errorBox) {
        Core.callAsync("authGoogleUrl", new JSONObject(), new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                String url = data.optString("url");
                store.codeVerifier = data.optString("codeVerifier");
                store.save();
                if (url.isEmpty()) { showError(errorBox, I18n.t("error")); return; }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    showError(errorBox, "Tidak ada browser untuk membuka login Google.");
                }
            }
            @Override public void onError(String err) { showError(errorBox, friendlyAuthError(err)); }
        });
    }

    /** Deep link azusa://auth-callback?code=... atau fragment access_token. */
    private boolean handleAuthIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri uri = intent.getData();
        if (!"azusa".equals(uri.getScheme())) return false;
        String code = uri.getQueryParameter("code");
        String fragment = uri.getFragment();
        if (code != null && !code.isEmpty()) {
            showLoadingScreen();
            JSONObject payload = new JSONObject();
            try {
                payload.put("code", code);
                payload.put("codeVerifier", store.codeVerifier);
            } catch (Exception ignored) {}
            Core.callAsync("authGoogleExchange", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    store.codeVerifier = "";
                    onSession(data);
                }
                @Override public void onError(String err) { showLogin(false, friendlyAuthError(err)); }
            });
            return true;
        }
        if (fragment != null && fragment.contains("access_token=")) {
            Map<String, String> params = new HashMap<String, String>();
            for (String pair : fragment.split("&")) {
                int eq = pair.indexOf('=');
                if (eq > 0) params.put(Uri.decode(pair.substring(0, eq)),
                        Uri.decode(pair.substring(eq + 1)));
            }
            final String access = params.get("access_token");
            if (access == null || access.isEmpty()) return false;
            showLoadingScreen();
            JSONObject payload = new JSONObject();
            try { payload.put("accessToken", access); } catch (Exception ignored) {}
            Core.callAsync("authUser", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    JSONObject session = new JSONObject();
                    try {
                        session.put("accessToken", access);
                        session.put("refreshToken", params.get("refresh_token") == null
                                ? "" : params.get("refresh_token"));
                        long exp = 0;
                        try { exp = Long.parseLong(params.get("expires_at")); } catch (Exception ignored2) {}
                        session.put("expiresAt", exp);
                        JSONObject user = data.optJSONObject("user");
                        if (user == null) user = data;
                        session.put("user", user);
                    } catch (Exception ignored) {}
                    JSONObject wrap = new JSONObject();
                    try { wrap.put("session", session); } catch (Exception ignored) {}
                    onSession(wrap);
                }
                @Override public void onError(String err) { showLogin(false, friendlyAuthError(err)); }
            });
            return true;
        }
        String errDesc = uri.getQueryParameter("error_description");
        if (errDesc != null && !errDesc.isEmpty()) {
            showLogin(false, errDesc);
            return true;
        }
        return false;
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
        nav.setBackgroundColor(Ui.MAIN);
        nav.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 8));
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
            cell.setMinimumHeight(Ui.dp(this, 52));
            Ui.Icon icon = Ui.icon(this, it[1], 24, active ? Ui.TEXT : Ui.MUTED);
            LinearLayout.LayoutParams ip = Ui.lp(Ui.dp(this, 24), Ui.dp(this, 24));
            ip.gravity = Gravity.CENTER_HORIZONTAL;
            cell.addView(icon, ip);
            TextView label = Ui.text(this, it[2], 11, active ? Ui.TEXT : Ui.MUTED, active);
            label.setGravity(Gravity.CENTER);
            cell.addView(label, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 2), 0, 0));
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
        ScrollView s = new ScrollView(this);
        s.setBackgroundColor(Ui.MAIN);
        s.setFillViewport(true);
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 24));
        s.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return s;
    }

    private TextView sectionTitle(String title) {
        TextView t = Ui.text(this, title, 20, Ui.TEXT, true);
        t.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 10));
        return t;
    }

    private View loadingView() {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        ProgressBar pb = new ProgressBar(this);
        LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, 36), Ui.dp(this, 36));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(pb, p);
        TextView t = Ui.text(this, I18n.t("loading"), 14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        col.setPadding(0, Ui.dp(this, 32), 0, Ui.dp(this, 32));
        return col;
    }

    private View errorView(String msg, final Runnable retry) {
        LinearLayout col = Ui.col(this);
        col.setGravity(Gravity.CENTER);
        TextView t = Ui.text(this, msg == null || msg.isEmpty() ? I18n.t("error") : msg,
                14, Ui.MUTED, false);
        t.setGravity(Gravity.CENTER);
        col.addView(t);
        TextView btn = Ui.pill(this, I18n.t("retry"), true, v -> { if (retry != null) retry.run(); });
        LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = Ui.dp(this, 14);
        col.addView(btn, p);
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 32), Ui.dp(this, 16), Ui.dp(this, 32));
        return col;
    }

    private void toast(String msg) {
        Toast toast = Toast.makeText(this, msg, Toast.LENGTH_SHORT);
        View v = toast.getView();
        if (v != null) {
            v.setBackground(Ui.round(0xFF2A2A2A, 999, this));
            if (v instanceof ViewGroup) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View child = g.getChildAt(i);
                    if (child instanceof TextView) {
                        ((TextView) child).setTextColor(Color.WHITE);
                        ((TextView) child).setPadding(Ui.dp(this, 18), Ui.dp(this, 10),
                                Ui.dp(this, 18), Ui.dp(this, 10));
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
        card.setBackground(Ui.round(Ui.CARD, 12, this));
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        boolean artist = "artist".equals(item.optString("type"));
        Ui.Cover cover = Ui.cover(this, item.optString("thumbnail"), 124, artist);
        cover.setRadiusDp(8);
        card.addView(cover, Ui.lp(Ui.dp(this, 124), Ui.dp(this, 124)));
        TextView title = Ui.ellipsize(Ui.text(this, item.optString("title"), 14, Ui.TEXT, true), 2);
        card.addView(title, Ui.lpM(Ui.dp(this, 124), ViewGroup.LayoutParams.WRAP_CONTENT,
                0, Ui.dp(this, 10), 0, 0));
        String sub = item.optString("subtitle");
        if (sub.isEmpty()) sub = songOf(item).artist;
        TextView subView = Ui.ellipsize(Ui.text(this, sub, 12, Ui.MUTED, false), 1);
        card.addView(subView, Ui.lpM(Ui.dp(this, 124), ViewGroup.LayoutParams.WRAP_CONTENT,
                0, Ui.dp(this, 2), 0, 0));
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
            item.put("thumbnail", song.thumbnail);
        } catch (Exception ignored) {}
        return itemCard(item);
    }

    /** Baris lagu: cover 48 radius 6, judul/artis, durasi, menu. */
    private View songRow(final Store.Song song, int number, final Runnable onClick) {
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6));
        row.setMinimumHeight(Ui.dp(this, 60));
        if (number > 0) {
            TextView num = Ui.text(this, String.valueOf(number), 14, Ui.MUTED, false);
            num.setGravity(Gravity.CENTER);
            row.addView(num, Ui.lp(Ui.dp(this, 28), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        Ui.Cover cover = Ui.cover(this, song.thumbnail, 48, false);
        cover.setRadiusDp(6);
        row.addView(cover, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        LinearLayout texts = Ui.col(this);
        boolean active = current != null && song.videoId.equals(current.videoId);
        texts.addView(Ui.ellipsize(Ui.text(this, song.title, 15,
                active ? Ui.ACCENT : Ui.TEXT, false), 1));
        texts.addView(Ui.ellipsize(Ui.text(this, song.artist, 13, Ui.MUTED, false), 1));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 12);
        row.addView(texts, tp);
        if (!song.duration.isEmpty()) {
            TextView dur = Ui.text(this, song.duration, 12, Ui.MUTED, false);
            row.addView(dur, Ui.lpM(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 6), 0, Ui.dp(this, 2), 0));
        }
        row.addView(Ui.iconButton(this, "more", 22, Ui.MUTED, v -> showSongMenu(song)));
        row.setOnClickListener(v -> { if (onClick != null) onClick.run(); });
        return row;
    }

    private View itemRow(final JSONObject item) {
        if (isPlayable(item)) {
            final Store.Song song = songOf(item);
            return songRow(song, 0, () -> playSingle(song, true));
        }
        LinearLayout row = Ui.row(this);
        row.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
        row.setMinimumHeight(Ui.dp(this, 60));
        boolean artist = "artist".equals(item.optString("type"));
        Ui.Cover cover = Ui.cover(this, item.optString("thumbnail"), 48, artist);
        cover.setRadiusDp(6);
        row.addView(cover, Ui.lp(Ui.dp(this, 48), Ui.dp(this, 48)));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.ellipsize(Ui.text(this, item.optString("title"), 15, Ui.TEXT, false), 1));
        String sub = item.optString("subtitle");
        if (!sub.isEmpty()) texts.addView(Ui.ellipsize(Ui.text(this, sub, 13, Ui.MUTED, false), 1));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 12);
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
            LinearLayout.LayoutParams p = Ui.lp(Ui.dp(this, 148),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) p.leftMargin = Ui.dp(this, 12);
            row.addView(cards.get(i), p);
        }
        hs.addView(row);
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

    /** Section katalog: list=true baris vertikal maks 10, selainnya rak. */
    private void addSection(LinearLayout col, JSONObject section) {
        JSONArray items = section.optJSONArray("items");
        if (items == null || items.length() == 0) return;
        String title = section.optString("title");
        if (!title.isEmpty()) col.addView(sectionTitle(title));
        if (section.optBoolean("list")) {
            int max = Math.min(items.length(), 10);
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

    // ================= Beranda =================
    private View buildHome() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col);

        SimpleDateFormat df = new SimpleDateFormat("EEEE, d MMMM yyyy",
                "en".equals(I18n.lang) ? Locale.US : new Locale("id", "ID"));
        TextView date = Ui.text(this, df.format(new Date()), 13, Ui.MUTED, false);
        col.addView(date);
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        String greet = hour < 11 ? I18n.t("good_morning")
                : hour < 18 ? I18n.t("good_afternoon") : I18n.t("good_evening");
        String name = store.displayName();
        TextView hello = Ui.text(this, greet + (name.isEmpty() ? "" : ", " + name), 26, Ui.TEXT, true);
        col.addView(hello, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, Ui.dp(this, 6)));

        final LinearLayout personal = Ui.col(this);
        col.addView(personal);
        buildPersonalShelves(personal);

        final LinearLayout catalog = Ui.col(this);
        col.addView(catalog);
        if (homeData != null) {
            addSections(catalog, homeData.optJSONArray("sections"));
        } else {
            catalog.addView(loadingView());
            Core.callAsync("home", new JSONObject(), new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    homeData = data;
                    catalog.removeAllViews();
                    addSections(catalog, data.optJSONArray("sections"));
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
        // Mix buat kamu (seed acak fav/riwayat)
        List<Store.Song> pool = new ArrayList<Store.Song>();
        pool.addAll(store.favorites);
        pool.addAll(store.history);
        if (!pool.isEmpty()) {
            final Store.Song mixSeed = pool.get(random.nextInt(pool.size()));
            final LinearLayout box = Ui.col(this);
            col.addView(box);
            JSONObject payload = new JSONObject();
            try { payload.put("videoId", mixSeed.videoId); } catch (Exception ignored) {}
            Core.callAsync("next", payload, new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    List<Store.Song> songs = songsFromQueue(data.optJSONArray("queue"));
                    if (songs.isEmpty()) return;
                    Collections.shuffle(songs, random);
                    box.addView(sectionTitle(I18n.t("mix_for_you")));
                    box.addView(shelfSongs(songs, songs, I18n.t("mix_for_you")));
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
            col.addView(sectionTitle(I18n.t("liked_songs")));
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
        card.setBackground(Ui.round(Ui.CARD, 12, this));
        card.setPadding(Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12), Ui.dp(this, 12));
        String thumb = p.tracks.isEmpty() ? "" : p.tracks.get(0).thumbnail;
        Ui.Cover cover = Ui.cover(this, thumb, 124, false);
        cover.setRadiusDp(8);
        card.addView(cover, Ui.lp(Ui.dp(this, 124), Ui.dp(this, 124)));
        card.addView(Ui.ellipsize(Ui.text(this, p.name, 14, Ui.TEXT, true), 2),
                Ui.lpM(Ui.dp(this, 124), ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        card.addView(Ui.text(this, p.tracks.size() + I18n.t("songs_count_suffix"), 12, Ui.MUTED, false),
                Ui.lpM(Ui.dp(this, 124), ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 2), 0, 0));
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
        ScrollView scroll = pageScroll(col);
        TextView title = Ui.text(this, I18n.t("search"), 26, Ui.TEXT, true);
        col.addView(title, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 14)));

        LinearLayout bar = Ui.row(this);
        bar.setBackground(Ui.round(Ui.ELEVATED, 999, this));
        bar.setPadding(Ui.dp(this, 16), Ui.dp(this, 2), Ui.dp(this, 8), Ui.dp(this, 2));
        bar.addView(Ui.icon(this, "search", 22, Ui.MUTED));
        final EditText input = new EditText(this);
        input.setHint(I18n.t("search_hint"));
        input.setHintTextColor(Ui.MUTED);
        input.setTextColor(Ui.TEXT);
        input.setTextSize(16);
        input.setSingleLine(true);
        input.setBackgroundColor(Color.TRANSPARENT);
        input.setText(searchQuery);
        input.setSelection(input.getText().length());
        LinearLayout.LayoutParams ip = Ui.lp(0, Ui.dp(this, 52));
        ip.weight = 1;
        ip.leftMargin = Ui.dp(this, 10);
        bar.addView(input, ip);
        col.addView(bar);

        final LinearLayout body = Ui.col(this);
        col.addView(body);

        final Runnable[] suggestTask = new Runnable[1];
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                final String q = s.toString().trim();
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
        } else {
            renderSearchHome(body, input);
        }
        return scroll;
    }

    private void renderSearchHome(final LinearLayout body, final EditText input) {
        body.removeAllViews();
        if (!store.searchRecents.isEmpty()) {
            body.addView(sectionTitle(I18n.t("recent_searches")));
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout row = Ui.row(this);
            for (final String q : store.searchRecents) {
                TextView chip = Ui.chip(this, q, false, v -> {
                    input.setText(q);
                    doSearch(q, body);
                });
                LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                p.rightMargin = Ui.dp(this, 8);
                row.addView(chip, p);
            }
            hs.addView(row);
            body.addView(hs);
        }
        body.addView(sectionTitle(I18n.t("explore_all")));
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
                    grid.addView(errorView(err, () -> showTab("search")));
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
            TextView tile = Ui.text(this, cat.optString("title"), 16, Color.WHITE, true);
            tile.setBackground(Ui.round(color, 12, this));
            tile.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
            tile.setGravity(Gravity.BOTTOM | Gravity.START);
            tile.setMinHeight(Ui.dp(this, 92));
            tile.setOnClickListener(v -> openCatalogDetail(
                    cat.optString("browseId"), cat.optString("params"), cat));
            LinearLayout.LayoutParams p = Ui.lp(0, Ui.dp(this, 92));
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
                    row.setPadding(Ui.dp(this2(), 8), Ui.dp(this2(), 12),
                            Ui.dp(this2(), 8), Ui.dp(this2(), 12));
                    row.setMinimumHeight(Ui.dp(this2(), 52));
                    row.addView(Ui.icon(this2(), "search", 20, Ui.MUTED));
                    TextView t = Ui.ellipsize(Ui.text(this2(), s, 15, Ui.TEXT, false), 1);
                    LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                    tp.weight = 1;
                    tp.leftMargin = Ui.dp(this2(), 14);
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
                body.addView(errorView(err, () -> doSearch(q, body)));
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
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 16), 0, Ui.dp(this, 4)));

        JSONArray sections = searchData == null ? null : searchData.optJSONArray("sections");
        if (sections == null || sections.length() == 0) {
            body.addView(errorView(I18n.t("empty_here"), null));
            return;
        }
        for (int i = 0; i < sections.length(); i++) {
            JSONObject section = sections.optJSONObject(i);
            if (section == null) continue;
            JSONArray items = section.optJSONArray("items");
            if (items == null || items.length() == 0) continue;
            String title = section.optString("title");
            boolean top = i == 0 && (title.toLowerCase(Locale.US).contains("top")
                    || title.toLowerCase(Locale.US).contains("teratas"));
            if (top) {
                body.addView(sectionTitle(I18n.t("top_result")));
                JSONObject first = items.optJSONObject(0);
                if (first != null) body.addView(topResultCard(first));
                for (int j = 1; j < Math.min(items.length(), 10); j++) {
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
                    for (int j = 0; j < Math.min(items.length(), 10); j++) {
                        JSONObject item = items.optJSONObject(j);
                        if (item != null) body.addView(itemRow(item));
                    }
                } else {
                    body.addView(shelfItems(items));
                }
            }
        }
    }

    private View topResultCard(final JSONObject item) {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.CARD, 12, this));
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20), Ui.dp(this, 20));
        boolean artist = "artist".equals(item.optString("type"));
        Ui.Cover cover = Ui.cover(this, item.optString("thumbnail"), 92, artist);
        cover.setRadiusDp(8);
        card.addView(cover, Ui.lp(Ui.dp(this, 92), Ui.dp(this, 92)));
        card.addView(Ui.ellipsize(Ui.text(this, item.optString("title"), 22, Ui.TEXT, true), 2),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 14), 0, 0));
        String sub = item.optString("subtitle");
        if (sub.isEmpty()) sub = songOf(item).artist;
        if (!sub.isEmpty()) {
            card.addView(Ui.ellipsize(Ui.text(this, sub, 14, Ui.MUTED, false), 1),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, 0));
        }
        card.setOnClickListener(v -> onItemClick(item));
        return card;
    }

    // ================= Tangga Lagu =================
    private View buildCharts() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col);
        col.addView(Ui.text(this, I18n.t("charts"), 26, Ui.TEXT, true));
        final LinearLayout body = Ui.col(this);
        col.addView(body);
        if (chartsData != null) {
            addSections(body, chartsData.optJSONArray("sections"));
        } else {
            body.addView(loadingView());
            Core.callAsync("charts", new JSONObject(), new Core.Callback() {
                @Override public void onOk(JSONObject data) {
                    chartsData = data;
                    body.removeAllViews();
                    addSections(body, data.optJSONArray("sections"));
                }
                @Override public void onError(String err) {
                    body.removeAllViews();
                    body.addView(errorView(err, () -> showTab("charts")));
                }
            });
        }
        return scroll;
    }

    // ================= Detail =================
    private void openCatalogDetail(String browseId, String params, JSONObject seedItem) {
        openCatalogDetail(browseId, params, seedItem, true);
    }

    private void openCatalogDetail(final String browseId, final String params,
                                   final JSONObject seedItem, final boolean push) {
        if (browseId == null || browseId.isEmpty()) return;
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col);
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
        row.addView(Ui.iconButton(this, "chevron_left", 26, Ui.TEXT, v -> onBackPressed()));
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
                playFromList(tracks, random.nextInt(tracks.size()), fTitle, true);
            });
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = Ui.dp(this, 12);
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
        svp.leftMargin = Ui.dp(this, 12);
        actions.addView(saveBtn, svp);
        body.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 10)));

        for (int i = 0; i < tracks.size(); i++) {
            final int idx = i;
            body.addView(songRow(tracks.get(i), i + 1,
                    () -> playFromList(tracks, idx, fTitle, true)));
        }
        addSections(body, data.optJSONArray("sections"));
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
        int tint = Ui.tintFrom(seed, 255);
        col.setBackground(Ui.gradient(tint, Ui.MAIN, 16, this));
        col.setPadding(Ui.dp(this, 20), Ui.dp(this, 24), Ui.dp(this, 20), Ui.dp(this, 20));
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        Ui.Cover cover = Ui.cover(this, thumb, 180, circle);
        cover.setRadiusDp(12);
        LinearLayout.LayoutParams cp = Ui.lp(Ui.dp(this, 180), Ui.dp(this, 180));
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        col.addView(cover, cp);
        if (kicker != null && !kicker.isEmpty()) {
            TextView k = Ui.text(this, kicker.toUpperCase(Locale.US), 12, Ui.MUTED, true);
            k.setGravity(Gravity.CENTER);
            col.addView(k, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
        }
        TextView t = Ui.text(this, title, 28, Ui.TEXT, true);
        t.setGravity(Gravity.CENTER);
        col.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView s = Ui.text(this, subtitle, 14, Ui.MUTED, false);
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
        f.setLayoutParams(Ui.lp(Ui.dp(this, 56), Ui.dp(this, 56)));
        Ui.Icon icon = Ui.icon(this, "play", 28, Color.BLACK);
        f.addView(icon, new FrameLayout.LayoutParams(Ui.dp(this, 28), Ui.dp(this, 28), Gravity.CENTER));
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
        ScrollView scroll = pageScroll(col);
        col.addView(backBar(title));
        String thumb = tracks.isEmpty() ? "" : tracks.get(0).thumbnail;
        LinearLayout header = Ui.col(this);
        if (liked) {
            header.setBackground(Ui.gradient(0xFF5038A0, 0xFF8B5CF6, 16, this));
            header.setPadding(Ui.dp(this, 20), Ui.dp(this, 24), Ui.dp(this, 20), Ui.dp(this, 20));
            header.setGravity(Gravity.CENTER_HORIZONTAL);
            FrameLayout heartBox = new FrameLayout(this);
            heartBox.setLayoutParams(Ui.lp(Ui.dp(this, 180), Ui.dp(this, 180)));
            Ui.Icon heart = Ui.icon(this, "heart_fill", 84, Color.WHITE);
            heartBox.addView(heart, new FrameLayout.LayoutParams(
                    Ui.dp(this, 84), Ui.dp(this, 84), Gravity.CENTER));
            header.addView(heartBox);
            TextView t = Ui.text(this, title, 28, Color.WHITE, true);
            t.setGravity(Gravity.CENTER);
            header.addView(t, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, 0));
            TextView s = Ui.text(this, tracks.size() + I18n.t("songs_count_suffix"),
                    14, 0xFFDDDDDD, false);
            s.setGravity(Gravity.CENTER);
            header.addView(s, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 6), 0, 0));
            col.addView(header);
        } else {
            col.addView(detailHeader(playlist == null ? title : playlist.id, thumb, false,
                    I18n.t("playlists"), title,
                    tracks.size() + I18n.t("songs_count_suffix"), ""));
        }
        LinearLayout actions = Ui.row(this);
        actions.setGravity(Gravity.CENTER);
        if (!tracks.isEmpty()) {
            final List<Store.Song> snapshot = new ArrayList<Store.Song>(tracks);
            actions.addView(playCircle(() -> playFromList(snapshot, 0, title, true)));
            TextView shuffleBtn = Ui.pill(this, I18n.t("shuffle"), false, v -> {
                store.shuffle = true;
                store.save();
                playFromList(snapshot, random.nextInt(snapshot.size()), title, true);
            });
            LinearLayout.LayoutParams sp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            sp.leftMargin = Ui.dp(this, 12);
            actions.addView(shuffleBtn, sp);
        }
        if (playlist != null) {
            TextView rename = Ui.pill(this, I18n.t("rename"), false,
                    v -> showRenamePlaylist(playlist, () ->
                            openLocalDetail(playlist.name, playlist.tracks, playlist, false, false)));
            LinearLayout.LayoutParams rp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rp.leftMargin = Ui.dp(this, 12);
            actions.addView(rename, rp);
            TextView delete = Ui.pill(this, I18n.t("delete"), false,
                    v -> confirmDialog(I18n.t("delete") + " \"" + playlist.name + "\"?", () -> {
                        store.deletePlaylist(playlist);
                        toast(I18n.t("removed_toast"));
                        showTab("library");
                    }));
            LinearLayout.LayoutParams dp2 = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            dp2.leftMargin = Ui.dp(this, 12);
            actions.addView(delete, dp2);
        }
        col.addView(actions, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 10)));
        if (tracks.isEmpty()) {
            col.addView(errorView(I18n.t("empty_here"), null));
        } else {
            final List<Store.Song> snapshot = new ArrayList<Store.Song>(tracks);
            for (int i = 0; i < snapshot.size(); i++) {
                final int idx = i;
                col.addView(songRow(snapshot.get(i), i + 1,
                        () -> playFromList(snapshot, idx, title, true)));
            }
        }
        setContent(scroll, push);
    }

    // ================= Library =================
    private View buildLibrary() {
        LinearLayout col = Ui.col(this);
        ScrollView scroll = pageScroll(col);
        col.addView(Ui.text(this, I18n.t("library"), 26, Ui.TEXT, true),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 14)));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = Ui.row(this);
        String[][] tabs = {
                {"playlists", I18n.t("playlists")}, {"favorites", I18n.t("favorites")},
                {"saved", I18n.t("saved")}, {"history", I18n.t("history")},
                {"stats", I18n.t("stats")}};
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
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 8)));

        if ("playlists".equals(libraryTab)) buildLibraryPlaylists(col);
        else if ("favorites".equals(libraryTab)) buildSongListTab(col, store.favorites, I18n.t("liked_songs"));
        else if ("history".equals(libraryTab)) buildSongListTab(col, store.history, I18n.t("history"));
        else if ("saved".equals(libraryTab)) buildSavedTab(col);
        else buildStatsTab(col);
        return scroll;
    }

    private void buildLibraryPlaylists(LinearLayout col) {
        LinearLayout actions1 = Ui.row(this);
        TextView newBtn = Ui.pill(this, I18n.t("new_playlist"), true, v -> showNewPlaylist(null));
        actions1.addView(newBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) newBtn.getLayoutParams()).weight = 1;
        TextView importBtn = Ui.pill(this, I18n.t("import_link"), false, v -> showImportDialog());
        LinearLayout.LayoutParams ip = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        ip.weight = 1;
        ip.leftMargin = Ui.dp(this, 10);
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
        rp.leftMargin = Ui.dp(this, 10);
        actions2.addView(restoreBtn, rp);
        col.addView(actions2, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, Ui.dp(this, 16)));

        // Kartu Lagu Disukai gradien ungu
        LinearLayout liked = Ui.row(this);
        liked.setBackground(Ui.gradient(0xFF5038A0, 0xFF8B5CF6, 12, this));
        liked.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        liked.setMinimumHeight(Ui.dp(this, 84));
        liked.addView(Ui.icon(this, "heart_fill", 36, Color.WHITE));
        LinearLayout texts = Ui.col(this);
        texts.addView(Ui.text(this, I18n.t("liked_songs"), 18, Color.WHITE, true));
        texts.addView(Ui.text(this, store.favorites.size() + I18n.t("songs_count_suffix"),
                13, 0xFFDDDDDD, false));
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 14);
        liked.addView(texts, tp);
        liked.setOnClickListener(v -> openLikedSongs());
        col.addView(liked, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 12)));

        if (store.playlists.isEmpty()) {
            col.addView(errorView(I18n.t("empty_here"), null));
        }
        for (final Store.Playlist p : store.playlists) {
            LinearLayout row = Ui.row(this);
            row.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 2), Ui.dp(this, 6));
            row.setMinimumHeight(Ui.dp(this, 64));
            String thumb = p.tracks.isEmpty() ? "" : p.tracks.get(0).thumbnail;
            Ui.Cover cover = Ui.cover(this, thumb, 52, false);
            cover.setRadiusDp(6);
            row.addView(cover, Ui.lp(Ui.dp(this, 52), Ui.dp(this, 52)));
            LinearLayout t2 = Ui.col(this);
            t2.addView(Ui.ellipsize(Ui.text(this, p.name, 16, Ui.TEXT, true), 1));
            t2.addView(Ui.text(this, p.tracks.size() + I18n.t("songs_count_suffix"),
                    13, Ui.MUTED, false));
            LinearLayout.LayoutParams tp2 = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp2.weight = 1;
            tp2.leftMargin = Ui.dp(this, 12);
            row.addView(t2, tp2);
            row.addView(Ui.iconButton(this, "more", 22, Ui.MUTED, v -> showPlaylistMenu(p)));
            row.setOnClickListener(v -> openLocalPlaylist(p));
            col.addView(row);
        }
    }

    private void buildSongListTab(LinearLayout col, List<Store.Song> songs, final String context) {
        if (songs.isEmpty()) {
            col.addView(errorView(I18n.t("empty_here"), null));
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
            col.addView(errorView(I18n.t("empty_here"), null));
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
            if (i % 2 == 0) p.rightMargin = Ui.dp(this, 12);
            row.addView(card, p);
        }
    }

    private void buildStatsTab(LinearLayout col) {
        // 4 kartu angka
        LinearLayout row1 = Ui.row(this);
        row1.addView(statCard(String.valueOf(store.totalPlays), I18n.t("total_plays")), weightLp());
        View c2 = statCard(String.valueOf(Math.round(store.totalMinutes)), I18n.t("minutes_listened"));
        LinearLayout.LayoutParams p2 = weightLp();
        p2.leftMargin = Ui.dp(this, 12);
        row1.addView(c2, p2);
        col.addView(row1, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 8), 0, 0));
        java.util.Set<String> artists = new java.util.HashSet<String>();
        for (Store.Song s : store.statSongs.values())
            if (!s.artist.isEmpty()) artists.add(s.artist);
        LinearLayout row2 = Ui.row(this);
        row2.addView(statCard(String.valueOf(store.statSongs.size()), I18n.t("unique_songs")), weightLp());
        View c4 = statCard(String.valueOf(artists.size()), I18n.t("artists"));
        LinearLayout.LayoutParams p4 = weightLp();
        p4.leftMargin = Ui.dp(this, 12);
        row2.addView(c4, p4);
        col.addView(row2, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));

        // Artis teratas
        Map<String, Integer> byArtist = new HashMap<String, Integer>();
        for (Map.Entry<String, Integer> e : store.playCounts.entrySet()) {
            Store.Song s = store.statSongs.get(e.getKey());
            if (s == null || s.artist.isEmpty()) continue;
            Integer c = byArtist.get(s.artist);
            byArtist.put(s.artist, (c == null ? 0 : c) + e.getValue());
        }
        List<Map.Entry<String, Integer>> artistList =
                new ArrayList<Map.Entry<String, Integer>>(byArtist.entrySet());
        Collections.sort(artistList, (a, b) -> b.getValue() - a.getValue());
        if (!artistList.isEmpty()) {
            col.addView(sectionTitle(I18n.t("top_artists")));
            int max = Math.min(artistList.size(), 10);
            for (int i = 0; i < max; i++) {
                Map.Entry<String, Integer> e = artistList.get(i);
                LinearLayout row = Ui.row(this);
                row.setMinimumHeight(Ui.dp(this, 52));
                row.setPadding(Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6), Ui.dp(this, 6));
                TextView num = Ui.text(this, String.valueOf(i + 1), 15, Ui.MUTED, true);
                num.setGravity(Gravity.CENTER);
                row.addView(num, Ui.lp(Ui.dp(this, 32), ViewGroup.LayoutParams.WRAP_CONTENT));
                TextView name = Ui.ellipsize(Ui.text(this, e.getKey(), 15, Ui.TEXT, false), 1);
                LinearLayout.LayoutParams np = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                np.weight = 1;
                row.addView(name, np);
                row.addView(Ui.text(this, e.getValue() + "×", 14, Ui.MUTED, false));
                col.addView(row);
            }
        }
        // Paling sering diputar
        List<Map.Entry<String, Integer>> songList =
                new ArrayList<Map.Entry<String, Integer>>(store.playCounts.entrySet());
        Collections.sort(songList, (a, b) -> b.getValue() - a.getValue());
        if (!songList.isEmpty()) {
            col.addView(sectionTitle(I18n.t("most_played")));
            List<Store.Song> top = new ArrayList<Store.Song>();
            int max = Math.min(songList.size(), 10);
            for (int i = 0; i < max; i++) {
                Store.Song s = store.statSongs.get(songList.get(i).getKey());
                if (s != null) top.add(s);
            }
            for (int i = 0; i < top.size(); i++) {
                final int idx = i;
                col.addView(songRow(top.get(i), i + 1,
                        () -> playFromList(top, idx, I18n.t("most_played"), true)));
            }
        }
        if (store.totalPlays == 0) col.addView(errorView(I18n.t("empty_here"), null));
    }

    private LinearLayout.LayoutParams weightLp() {
        LinearLayout.LayoutParams p = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.weight = 1;
        return p;
    }

    private View statCard(String value, String label) {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.CARD, 12, this));
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16));
        card.addView(Ui.text(this, value, 28, Ui.ACCENT, true));
        card.addView(Ui.text(this, label, 13, Ui.MUTED, false),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 4), 0, 0));
        return card;
    }

    // ================= Dialog & menu =================
    private AlertDialog.Builder dialogBuilder() {
        return new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert);
    }

    private void confirmDialog(String message, final Runnable onYes) {
        dialogBuilder()
                .setMessage(message)
                .setPositiveButton(I18n.t("delete"), (d, w) -> onYes.run())
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    private void showNewPlaylist(final Store.Song addAfter) {
        final EditText input = input(I18n.t("playlist_name"), false);
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), 0);
        wrap.addView(input);
        dialogBuilder()
                .setTitle(I18n.t("new_playlist"))
                .setView(wrap)
                .setPositiveButton(I18n.t("create"), (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "Playlist " + (store.playlists.size() + 1);
                    Store.Playlist p = store.createPlaylist(name, null);
                    if (addAfter != null) {
                        p.tracks.add(addAfter);
                        store.save();
                        store.pushPlaylistTracks(p);
                        toast(I18n.t("saved_toast"));
                    } else {
                        toast(I18n.t("saved_toast"));
                        if ("library".equals(tab)) showTab("library");
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    private void showRenamePlaylist(final Store.Playlist playlist, final Runnable after) {
        final EditText input = input(I18n.t("playlist_name"), false);
        input.setText(playlist.name);
        input.setSelection(input.getText().length());
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), 0);
        wrap.addView(input);
        dialogBuilder()
                .setTitle(I18n.t("rename"))
                .setView(wrap)
                .setPositiveButton(I18n.t("save"), (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (!name.isEmpty()) {
                        store.renamePlaylist(playlist, name);
                        toast(I18n.t("saved_toast"));
                        if (after != null) after.run();
                    }
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    private void showPlaylistMenu(final Store.Playlist p) {
        String[] items = {I18n.t("play"), I18n.t("shuffle"), I18n.t("rename"), I18n.t("delete")};
        dialogBuilder().setTitle(p.name).setItems(items, (d, which) -> {
            if (which == 0 && !p.tracks.isEmpty()) playFromList(p.tracks, 0, p.name, true);
            else if (which == 1 && !p.tracks.isEmpty()) {
                store.shuffle = true;
                store.save();
                playFromList(p.tracks, random.nextInt(p.tracks.size()), p.name, true);
            } else if (which == 2) {
                showRenamePlaylist(p, () -> { if ("library".equals(tab)) showTab("library"); });
            } else if (which == 3) {
                confirmDialog(I18n.t("delete") + " \"" + p.name + "\"?", () -> {
                    store.deletePlaylist(p);
                    toast(I18n.t("removed_toast"));
                    if ("library".equals(tab)) showTab("library");
                });
            }
        }).show();
    }

    private void showSongMenu(final Store.Song song) {
        boolean fav = store.isFavorite(song.videoId);
        List<String> items = new ArrayList<String>();
        items.add(I18n.t("play_next"));
        items.add(I18n.t("add_to_queue"));
        items.add((fav ? "✓ " : "") + I18n.t("favorite"));
        items.add(I18n.t("add_to_playlist"));
        items.add(I18n.t("download"));
        items.add(I18n.t("share"));
        if (!song.artistBrowseId.isEmpty()) items.add(I18n.t("go_to_artist"));
        dialogBuilder().setTitle(song.title)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    switch (which) {
                        case 0: playNext(song); break;
                        case 1: addToQueue(song); break;
                        case 2: {
                            boolean now = store.toggleFavorite(song);
                            toast(now ? I18n.t("saved_toast") : I18n.t("removed_toast"));
                            refreshPlayerUi();
                            break;
                        }
                        case 3: showAddToPlaylist(song); break;
                        case 4: downloadSong(song); break;
                        case 5: shareSong(song); break;
                        case 6: {
                            JSONObject seed = new JSONObject();
                            try {
                                seed.put("type", "artist");
                                seed.put("title", song.artist);
                            } catch (Exception ignored) {}
                            closeNowPlaying();
                            openCatalogDetail(song.artistBrowseId, "", seed);
                            break;
                        }
                    }
                }).show();
    }

    private void showAddToPlaylist(final Store.Song song) {
        List<String> names = new ArrayList<String>();
        names.add("+ " + I18n.t("new_playlist"));
        for (Store.Playlist p : store.playlists) names.add(p.name);
        dialogBuilder().setTitle(I18n.t("add_to_playlist"))
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        showNewPlaylist(song);
                        return;
                    }
                    Store.Playlist p = store.playlists.get(which - 1);
                    for (Store.Song s : p.tracks) {
                        if (s.videoId.equals(song.videoId)) {
                            toast("Sudah ada di playlist");
                            return;
                        }
                    }
                    p.tracks.add(song);
                    store.save();
                    store.pushPlaylistTracks(p);
                    toast(I18n.t("saved_toast"));
                }).show();
    }

    private void showImportDialog() {
        final EditText input = input(I18n.t("import_hint"), false);
        LinearLayout wrap = Ui.col(this);
        wrap.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), 0);
        wrap.addView(input);
        dialogBuilder()
                .setTitle(I18n.t("import_link"))
                .setView(wrap)
                .setPositiveButton(I18n.t("import_action"), (d, w) -> {
                    String url = input.getText().toString().trim();
                    if (!url.isEmpty()) importFromLink(url);
                })
                .setNegativeButton(I18n.t("cancel"), null)
                .show();
    }

    private void importFromLink(final String url) {
        toast(I18n.t("importing"));
        JSONObject payload = new JSONObject();
        try { payload.put("url", url); } catch (Exception ignored) {}
        Core.callAsync("resolve", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                String kind = data.optString("kind");
                if ("spotify".equals(kind) || data.has("type") && data.has("id")
                        && !data.has("browseId")) {
                    importSpotify(data.optString("type"), data.optString("id"));
                } else if (!data.optString("browseId").isEmpty()) {
                    importBrowse(data.optString("browseId"), data.optString("params"));
                } else if (!data.optString("playlistId").isEmpty()) {
                    importBrowse("VL" + data.optString("playlistId"), "");
                } else if (!data.optString("videoId").isEmpty()) {
                    List<Store.Song> one = new ArrayList<Store.Song>();
                    one.add(Store.Song.fromRow(data));
                    saveImported("Impor", one);
                } else {
                    toast(I18n.t("error"));
                }
            }
            @Override public void onError(String err) { toast(err); }
        });
    }

    private void importSpotify(String type, String id) {
        JSONObject payload = new JSONObject();
        try { payload.put("type", type); payload.put("id", id); } catch (Exception ignored) {}
        Core.callAsync("importSpotify", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                List<Store.Song> tracks = songsFromQueue(data.optJSONArray("tracks"));
                String title = data.optString("title");
                saveImported(title.isEmpty() ? "Spotify" : title, tracks);
            }
            @Override public void onError(String err) { toast(err); }
        });
    }

    private void importBrowse(String browseId, String params) {
        JSONObject payload = new JSONObject();
        try {
            payload.put("id", browseId);
            if (params != null && !params.isEmpty()) payload.put("params", params);
        } catch (Exception ignored) {}
        Core.callAsync("browse", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                List<Store.Song> tracks = songsFromQueue(data.optJSONArray("tracks"));
                JSONObject header = data.optJSONObject("header");
                String title = header == null ? "" : header.optString("title");
                saveImported(title.isEmpty() ? "Playlist" : title, tracks);
            }
            @Override public void onError(String err) { toast(err); }
        });
    }

    private void saveImported(String title, List<Store.Song> tracks) {
        if (tracks.isEmpty()) { toast(I18n.t("empty_here")); return; }
        Store.Playlist p = store.createPlaylist(title, null);
        p.tracks.addAll(tracks);
        store.save();
        store.pushPlaylistTracks(p);
        toast(I18n.t("saved_toast") + ": " + title + " (" + tracks.size() + ")");
        libraryTab = "playlists";
        if ("library".equals(tab)) showTab("library");
    }

    // ================= Cadangkan / Pulihkan =================
    private void startBackup() {
        try {
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("application/json");
            intent.putExtra(Intent.EXTRA_TITLE, "azusa-backup.json");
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

    private String backupJson() {
        JSONObject o = new JSONObject();
        try {
            JSONArray fav = new JSONArray();
            for (Store.Song s : store.favorites) fav.put(s.toJson());
            o.put("favorites", fav);
            JSONArray pls = new JSONArray();
            for (Store.Playlist p : store.playlists) pls.put(p.toJson());
            o.put("playlists", pls);
            JSONArray sav = new JSONArray();
            for (Store.SavedItem it : store.saved) sav.put(it.toJson());
            o.put("saved", sav);
            JSONArray hist = new JSONArray();
            for (Store.Song s : store.history) hist.put(s.toJson());
            o.put("history", hist);
        } catch (Exception ignored) {}
        return o.toString();
    }

    private void restoreFromJson(String json) {
        try {
            JSONObject o = new JSONObject(json);
            List<Store.Song> fav = new ArrayList<Store.Song>();
            JSONArray favArr = o.optJSONArray("favorites");
            if (favArr != null) for (int i = 0; i < favArr.length(); i++) {
                JSONObject so = favArr.optJSONObject(i);
                if (so != null) fav.add(Store.Song.fromJson(so));
            }
            store.favorites = fav;
            List<Store.Playlist> pls = new ArrayList<Store.Playlist>();
            JSONArray plsArr = o.optJSONArray("playlists");
            if (plsArr != null) for (int i = 0; i < plsArr.length(); i++) {
                JSONObject po = plsArr.optJSONObject(i);
                if (po == null) continue;
                Store.Playlist p = Store.Playlist.fromJson(po);
                if (!p.id.startsWith("local-")) p.id = "local-" + System.currentTimeMillis() + "-" + i;
                pls.add(p);
            }
            store.playlists = pls;
            List<Store.SavedItem> sav = new ArrayList<Store.SavedItem>();
            JSONArray savArr = o.optJSONArray("saved");
            if (savArr != null) for (int i = 0; i < savArr.length(); i++) {
                JSONObject so = savArr.optJSONObject(i);
                if (so != null) sav.add(Store.SavedItem.fromJson(so));
            }
            store.saved = sav;
            store.save();
            store.pushAllLibrary();
            toast(I18n.t("saved_toast"));
            if ("library".equals(tab)) showTab("library");
        } catch (Exception e) {
            toast(I18n.t("error"));
        }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (requestCode == REQ_BACKUP) {
            new Thread(() -> {
                try {
                    OutputStream out = getContentResolver().openOutputStream(uri);
                    if (out != null) {
                        out.write(backupJson().getBytes("UTF-8"));
                        out.close();
                    }
                    handler.post(() -> toast(I18n.t("saved_toast")));
                } catch (Exception e) {
                    handler.post(() -> toast(I18n.t("error")));
                }
            }).start();
        } else if (requestCode == REQ_RESTORE) {
            new Thread(() -> {
                try {
                    InputStream in = getContentResolver().openInputStream(uri);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) sb.append(line);
                    reader.close();
                    final String json = sb.toString();
                    handler.post(() -> restoreFromJson(json));
                } catch (Exception e) {
                    handler.post(() -> toast(I18n.t("error")));
                }
            }).start();
        }
    }

    // ================= Pengaturan =================
    private View settingsCard(String title) {
        LinearLayout card = Ui.col(this);
        card.setBackground(Ui.round(Ui.CARD, 12, this));
        card.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18));
        card.addView(Ui.text(this, title, 17, Ui.TEXT, true),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, 0, 0, Ui.dp(this, 14)));
        return card;
    }

    private View settingsRow(String label, View control) {
        LinearLayout row = Ui.row(this);
        row.setMinimumHeight(Ui.dp(this, 52));
        TextView t = Ui.text(this, label, 15, Ui.TEXT, false);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        row.addView(t, tp);
        if (control != null) row.addView(control);
        return row;
    }

    private View segmented(String[] labels, int selected, final java.util.function.IntConsumer onPick) {
        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.round(Ui.ELEVATED, 999, this));
        row.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            TextView seg = Ui.text(this, labels[i], 13,
                    i == selected ? Color.BLACK : Ui.TEXT, true);
            seg.setGravity(Gravity.CENTER);
            seg.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
            seg.setMinHeight(Ui.dp(this, 40));
            if (i == selected) seg.setBackground(Ui.round(Ui.ACCENT, 999, this));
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
        ScrollView scroll = pageScroll(col);
        col.addView(Ui.text(this, I18n.t("settings"), 26, Ui.TEXT, true),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0, 0, 0, Ui.dp(this, 16)));

        // Akun
        LinearLayout account = (LinearLayout) settingsCard(I18n.t("account"));
        LinearLayout who = Ui.row(this);
        FrameLayout avatar = new FrameLayout(this);
        avatar.setBackground(Ui.round(Ui.ACCENT, 999, this));
        avatar.setLayoutParams(Ui.lp(Ui.dp(this, 52), Ui.dp(this, 52)));
        String name = store.displayName();
        String initial = name.isEmpty() ? "A" : name.substring(0, 1).toUpperCase(Locale.US);
        TextView initialView = Ui.text(this, initial, 22, Color.BLACK, true);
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
        final EditText nameInput = input(I18n.t("change_name"), false);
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
                    toast(I18n.t("saved_toast"));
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
        final TextView deleteBtn = Ui.text(this, I18n.t("delete_account"), 14, 0xFFF87171, true);
        deleteBtn.setGravity(Gravity.CENTER);
        deleteBtn.setMinHeight(Ui.dp(this, 48));
        deleteBtn.setOnClickListener(v -> {
            if (!deleteArmed[0]) {
                deleteArmed[0] = true;
                deleteBtn.setText(I18n.t("confirm_again"));
                handler.postDelayed(() -> {
                    deleteArmed[0] = false;
                    deleteBtn.setText(I18n.t("delete_account"));
                }, 4000);
                return;
            }
            deleteBtn.setText(I18n.t("loading"));
            store.deleteAllUserData(() -> logout());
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
            dot.setBackground(Ui.roundStroke(Ui.ACCENTS[i],
                    selected ? Ui.TEXT : Color.TRANSPARENT, 999, this));
            LinearLayout.LayoutParams dp = Ui.lp(Ui.dp(this, 44), Ui.dp(this, 44));
            if (i > 0) dp.leftMargin = Ui.dp(this, 10);
            dot.setLayoutParams(dp);
            if (selected) {
                Ui.Icon check = Ui.icon(this, "check", 22, Color.BLACK);
                dot.addView(check, new FrameLayout.LayoutParams(
                        Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER));
            }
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
        LinearLayout dataActions = Ui.row(this);
        TextView backupBtn = Ui.pill(this, I18n.t("backup"), false, v -> startBackup());
        dataActions.addView(backupBtn, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) backupBtn.getLayoutParams()).weight = 1;
        TextView restoreBtn = Ui.pill(this, I18n.t("restore"), false, v -> startRestore());
        LinearLayout.LayoutParams rp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.weight = 1;
        rp.leftMargin = Ui.dp(this, 10);
        dataActions.addView(restoreBtn, rp);
        data.addView(dataActions);
        final boolean[] clearArmed = {false};
        final TextView clearBtn = Ui.text(this, I18n.t("clear_history"), 14, 0xFFF87171, true);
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
            toast(I18n.t("removed_toast"));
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
        TextView guide = Ui.text(this,
                "Agar lagu lanjut saat layar mati di Infinix/XOS:\n"
                        + "1. Phone Master → Auto-start: izinkan Azusa Music.\n"
                        + "2. Pengaturan → Baterai → Battery Lab / Power Marathon: jangan batasi Azusa.\n"
                        + "3. Matikan \"Stop app when idle\" untuk Azusa bila ada.\n"
                        + "4. Kunci Azusa di recent apps (ikon gembok).",
                13, Ui.MUTED, false);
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
        about.setGravity(Gravity.CENTER_HORIZONTAL);
        about.addView(logoMark(56));
        TextView appName = Ui.text(this, "Azusa Music", 18, Ui.TEXT, true);
        appName.setGravity(Gravity.CENTER);
        about.addView(appName, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 12), 0, 0));
        TextView version = Ui.text(this, I18n.t("version"), 13, Ui.MUTED, false);
        version.setGravity(Gravity.CENTER);
        about.addView(version, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, 0));
        TextView credit = Ui.text(this, "Fork dari Rich Music (ramax100/YT-Music-Mod), "
                + "di-rebrand jadi Azusa Music.", 13, Ui.MUTED, false);
        credit.setGravity(Gravity.CENTER);
        about.addView(credit, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 10), 0, 0));
        col.addView(about);
        return scroll;
    }

    // ================= Pemutaran =================
    private void playSingle(Store.Song song, boolean openNp) {
        queue.clear();
        queue.add(song);
        qIndex = 0;
        queueContext = "";
        startCurrent(true);
        if (store.autoplay) fetchRadio(song, true);
        if (openNp) openNowPlaying();
    }

    private void playFromList(List<Store.Song> list, int index, String context, boolean openNp) {
        if (list.isEmpty() || index < 0 || index >= list.size()) return;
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
        if (current != null && song.videoId.equals(current.videoId) || inQueue(song.videoId)) {
            toast(I18n.t("already_in_queue"));
            return;
        }
        userQueue.add(0, song);
        persistQueue();
        toast(I18n.t("will_play_next"));
    }

    private void addToQueue(Store.Song song) {
        if (current != null && song.videoId.equals(current.videoId) || inQueue(song.videoId)) {
            toast(I18n.t("already_in_queue"));
            return;
        }
        userQueue.add(song);
        persistQueue();
        toast(I18n.t("added_to_queue"));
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
        toast(message == null || message.isEmpty() ? I18n.t("error") : message);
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
            store.save();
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
                if (progressUrl.isEmpty()) { toast(I18n.t("error")); return; }
                pollDownload(song, progressUrl, 0);
            }
            @Override public void onError(String err) { toast(err); }
        });
    }

    private void pollDownload(final Store.Song song, final String progressUrl, final int attempt) {
        if (attempt > 96) { toast(I18n.t("error")); return; }
        JSONObject payload = new JSONObject();
        try { payload.put("progressUrl", progressUrl); } catch (Exception ignored) {}
        Core.callAsync("downloadProgress", payload, new Core.Callback() {
            @Override public void onOk(JSONObject data) {
                if (data.optBoolean("failed")) { toast(I18n.t("error")); return; }
                if (data.optBoolean("done")) {
                    String url = data.optString("url");
                    if (url.isEmpty()) { toast(I18n.t("error")); return; }
                    enqueueDownload(song, url);
                    return;
                }
                if (attempt % 4 == 0) {
                    String text = data.optString("text");
                    int progress = data.optInt("progress", -1);
                    toast(I18n.t("downloading") + (progress >= 0 ? " " + progress + "%"
                            : text.isEmpty() ? "" : " " + text));
                }
                handler.postDelayed(() -> pollDownload(song, progressUrl, attempt + 1), 2500);
            }
            @Override public void onError(String err) {
                handler.postDelayed(() -> pollDownload(song, progressUrl, attempt + 1), 2500);
            }
        });
    }

    private void enqueueDownload(Store.Song song, String url) {
        try {
            String name = (song.artist.isEmpty() ? "" : song.artist + " - ") + song.title + ".mp3";
            name = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
            request.setTitle(name);
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            if (dm != null) dm.enqueue(request);
            toast(I18n.t("download_done"));
        } catch (Exception e) {
            toast(I18n.t("error"));
        }
    }

    // ================= Miniplayer =================
    private LinearLayout buildMiniPlayer() {
        LinearLayout wrap = Ui.col(this);
        wrap.setBackgroundColor(Ui.MAIN);
        // progress tipis
        FrameLayout progressTrack = new FrameLayout(this);
        progressTrack.setBackgroundColor(Ui.BORDER);
        miniProgressFill = new View(this);
        miniProgressFill.setBackgroundColor(Ui.ACCENT);
        progressTrack.addView(miniProgressFill, new FrameLayout.LayoutParams(
                0, Math.max(2, Ui.dp(this, 3))));
        wrap.addView(progressTrack, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(2, Ui.dp(this, 3))));

        LinearLayout row = Ui.row(this);
        row.setBackground(Ui.round(Ui.CARD, 12, this));
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        LinearLayout.LayoutParams rowLp = Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.setMargins(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        miniCover = Ui.cover(this, "", 52, false);
        miniCover.setRadiusDp(6);
        row.addView(miniCover, Ui.lp(Ui.dp(this, 52), Ui.dp(this, 52)));
        LinearLayout texts = Ui.col(this);
        miniTitle = Ui.ellipsize(Ui.text(this, "", 15, Ui.TEXT, true), 1);
        miniArtist = Ui.ellipsize(Ui.text(this, "", 13, Ui.MUTED, false), 1);
        texts.addView(miniTitle);
        texts.addView(miniArtist);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        tp.leftMargin = Ui.dp(this, 12);
        row.addView(texts, tp);
        FrameLayout heartBtn = Ui.iconButton(this, "heart", 24, Ui.MUTED, v -> {
            if (current == null) return;
            boolean now = store.toggleFavorite(current);
            toast(now ? I18n.t("saved_toast") : I18n.t("removed_toast"));
            refreshPlayerUi();
        });
        miniHeartIcon = (Ui.Icon) heartBtn.getChildAt(0);
        row.addView(heartBtn);
        FrameLayout playBtn = Ui.iconButton(this, "play", 30, Ui.TEXT, v -> togglePlay());
        miniPlayIcon = (Ui.Icon) playBtn.getChildAt(0);
        row.addView(playBtn);
        row.addView(Ui.iconButton(this, "next", 26, Ui.TEXT, v -> next(false)));
        row.setOnClickListener(v -> openNowPlaying());
        wrap.addView(row, rowLp);
        wrap.setVisibility(View.GONE);
        return wrap;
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
        boolean playing = !cuedOnly && player.isPlaying();
        // Ikon play/pause diganti dengan membuat ulang drawable via tag nama:
        replaceIcon(miniPlayIcon, playing ? "pause" : "play", Ui.TEXT);
        boolean fav = store.isFavorite(current.videoId);
        replaceIcon(miniHeartIcon, fav ? "heart_fill" : "heart", fav ? Ui.ACCENT : Ui.MUTED);
        if (nowPlayingLayer != null) {
            if (npPlayIcon != null) replaceIcon(npPlayIcon, playing ? "pause" : "play", Color.BLACK);
            if (npHeartIcon != null)
                replaceIcon(npHeartIcon, fav ? "heart_fill" : "heart", fav ? Ui.ACCENT : Ui.TEXT);
        }
    }

    /** Ganti ikon di tempat (parent & layout dipertahankan). */
    private void replaceIcon(Ui.Icon old, String name, int color) {
        if (old == null || old.getParent() == null) return;
        ViewGroup parent = (ViewGroup) old.getParent();
        int idx = parent.indexOfChild(old);
        ViewGroup.LayoutParams lp = old.getLayoutParams();
        Ui.Icon fresh = new Ui.Icon(this, name, color);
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
        LinearLayout col = Ui.col(this);
        int tint = Ui.tintFrom(current == null ? "" : current.videoId, 255);
        col.setBackground(Ui.gradient(Ui.dark ? darken(tint) : tint, Ui.BG, 0, this));

        LinearLayout top = Ui.row(this);
        top.setPadding(Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 4));
        top.addView(Ui.iconButton(this, "chevron_down", 28, Ui.TEXT, v -> closeNowPlaying()));
        TextView title = Ui.text(this, queueContext.isEmpty()
                ? I18n.t("now_playing") : queueContext, 14, Ui.TEXT, true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.weight = 1;
        top.addView(title, tp);
        top.addView(Ui.iconButton(this, "clock", 24,
                sleepAtMs > 0 ? Ui.ACCENT : Ui.TEXT, v -> showSleepTimer()));
        col.addView(top);

        // Tab Lagu/Lirik/Antrean/Terkait
        LinearLayout tabs = Ui.row(this);
        tabs.setGravity(Gravity.CENTER);
        tabs.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        String[][] tabDefs = {
                {"song", I18n.t("song_tab")}, {"lyrics", I18n.t("lyrics")},
                {"queue", I18n.t("queue")}, {"related", I18n.t("related")}};
        for (final String[] td : tabDefs) {
            TextView chip = Ui.chip(this, td[1], td[0].equals(npTab), v -> {
                npTab = td[0];
                rebuildNowPlaying();
            });
            LinearLayout.LayoutParams p = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            p.rightMargin = Ui.dp(this, 8);
            tabs.addView(chip, p);
        }
        col.addView(tabs);

        LinearLayout body = Ui.col(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        body.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 28));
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
        return col;
    }

    private int darken(int color) {
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        hsv[2] = Math.min(hsv[2], 0.35f);
        return Color.HSVToColor(hsv);
    }

    private void buildSongTab(LinearLayout body) {
        int artSize = Math.min(getResources().getDisplayMetrics().widthPixels
                - Ui.dp(this, 40), Ui.dp(this, 340));
        npCover = new Ui.Cover(this);
        npCover.setRadiusDp(12);
        npCover.load(current.thumbnail);
        LinearLayout.LayoutParams cp = Ui.lp(artSize, artSize);
        cp.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(npCover, cp);

        npTitle = Ui.ellipsize(Ui.text(this, current.title, 24, Ui.TEXT, true), 2);
        body.addView(npTitle, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 22), 0, 0));
        npArtist = Ui.ellipsize(Ui.text(this, current.artist, 16, Ui.MUTED, false), 1);
        body.addView(npArtist, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 4), 0, Ui.dp(this, 18)));

        npSeek = new SeekBar(this);
        npSeek.setMax(1000);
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
        npPos = Ui.text(this, "0:00", 12, Ui.MUTED, false);
        npDur = Ui.text(this, current.duration.isEmpty() ? "0:00" : current.duration,
                12, Ui.MUTED, false);
        npDur.setGravity(Gravity.END);
        times.addView(npPos, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) npPos.getLayoutParams()).weight = 1;
        times.addView(npDur, Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT));
        ((LinearLayout.LayoutParams) npDur.getLayoutParams()).weight = 1;
        body.addView(times);

        // Kontrol: acak / prev / play besar / next / ulang
        LinearLayout controls = Ui.row(this);
        controls.setGravity(Gravity.CENTER);
        FrameLayout shuffleBtn = Ui.iconButton(this, "shuffle", 24,
                store.shuffle ? Ui.ACCENT : Ui.MUTED, v -> {
                    store.shuffle = !store.shuffle;
                    store.save();
                    store.pushSettings();
                    rebuildNowPlaying();
                });
        npShuffleIcon = (Ui.Icon) shuffleBtn.getChildAt(0);
        controls.addView(shuffleBtn);
        controls.addView(Ui.iconButton(this, "prev", 34, Ui.TEXT, v -> prev()));
        FrameLayout playBtn = new FrameLayout(this);
        playBtn.setBackground(Ui.round(Ui.ACCENT, 999, this));
        LinearLayout.LayoutParams pbp = Ui.lp(Ui.dp(this, 68), Ui.dp(this, 68));
        pbp.leftMargin = Ui.dp(this, 14);
        pbp.rightMargin = Ui.dp(this, 14);
        playBtn.setLayoutParams(pbp);
        boolean playing = !cuedOnly && player.isPlaying();
        npPlayIcon = Ui.icon(this, playing ? "pause" : "play", 34, Color.BLACK);
        playBtn.addView(npPlayIcon, new FrameLayout.LayoutParams(
                Ui.dp(this, 34), Ui.dp(this, 34), Gravity.CENTER));
        playBtn.setOnClickListener(v -> togglePlay());
        controls.addView(playBtn);
        controls.addView(Ui.iconButton(this, "next", 34, Ui.TEXT, v -> next(false)));
        FrameLayout repeatBtn = Ui.iconButton(this, "repeat", 24,
                store.repeat > 0 ? Ui.ACCENT : Ui.MUTED, v -> {
                    store.repeat = (store.repeat + 1) % 3;
                    store.save();
                    store.pushSettings();
                    toast(store.repeat == 0 ? "Ulang mati"
                            : store.repeat == 1 ? "Ulang semua" : "Ulang satu");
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
                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 14), 0, Ui.dp(this, 18)));

        // Pill Favorit / Playlist / Lainnya
        LinearLayout pills = Ui.row(this);
        pills.setGravity(Gravity.CENTER);
        boolean fav = store.isFavorite(current.videoId);
        FrameLayout heartBtn = Ui.iconButton(this, fav ? "heart_fill" : "heart", 24,
                fav ? Ui.ACCENT : Ui.TEXT, v -> {
                    boolean now = store.toggleFavorite(current);
                    toast(now ? I18n.t("saved_toast") : I18n.t("removed_toast"));
                    refreshPlayerUi();
                });
        npHeartIcon = (Ui.Icon) heartBtn.getChildAt(0);
        pills.addView(heartBtn);
        TextView favLabel = Ui.text(this, I18n.t("favorite"), 13, Ui.TEXT, true);
        pills.addView(favLabel);
        TextView playlistPill = Ui.pill(this, I18n.t("add_to_playlist"), false,
                v -> showAddToPlaylist(current));
        LinearLayout.LayoutParams pp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.leftMargin = Ui.dp(this, 14);
        pills.addView(playlistPill, pp);
        TextView morePill = Ui.pill(this, I18n.t("more"), false, v -> showNpMoreMenu());
        LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.leftMargin = Ui.dp(this, 10);
        pills.addView(morePill, mp);
        body.addView(pills);

        // Volume kecil
        LinearLayout volRow = Ui.row(this);
        volRow.setPadding(0, Ui.dp(this, 16), 0, 0);
        volRow.addView(Ui.text(this, "Vol", 12, Ui.MUTED, true));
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
        npLyricPreview = Ui.text(this, "", 16, Ui.TEXT, true);
        npLyricPreview.setGravity(Gravity.CENTER);
        npLyricPreview.setPadding(Ui.dp(this, 12), Ui.dp(this, 22), Ui.dp(this, 12), 0);
        npLyricPreview.setOnClickListener(v -> {
            npTab = "lyrics";
            rebuildNowPlaying();
        });
        body.addView(npLyricPreview, Ui.lp(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void showNpMoreMenu() {
        final String[] items = {
                I18n.t("download"), I18n.t("share"),
                I18n.t("speed") + ": " + store.speed + "×",
                "SponsorBlock: " + (store.sbOn ? "ON" : "OFF"),
                I18n.t("autoplay") + ": " + (store.autoplay ? "ON" : "OFF"),
                I18n.t("quality") + ": Otomatis (terbaik)"};
        dialogBuilder().setTitle(current.title).setItems(items, (d, which) -> {
            switch (which) {
                case 0: downloadSong(current); break;
                case 1: shareSong(current); break;
                case 2: {
                    float[] speeds = {0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
                    int idx = 2;
                    for (int i = 0; i < speeds.length; i++)
                        if (Math.abs(speeds[i] - store.speed) < 0.01f) idx = i;
                    store.speed = speeds[(idx + 1) % speeds.length];
                    store.save();
                    store.pushSettings();
                    player.setSpeed(store.speed);
                    toast(I18n.t("speed") + " " + store.speed + "×");
                    break;
                }
                case 3:
                    store.sbOn = !store.sbOn;
                    store.save();
                    store.pushSettings();
                    applyPlayerSettings();
                    toast("SponsorBlock " + (store.sbOn ? "ON" : "OFF"));
                    break;
                case 4:
                    store.autoplay = !store.autoplay;
                    store.save();
                    store.pushSettings();
                    toast(I18n.t("autoplay") + " " + (store.autoplay ? "ON" : "OFF"));
                    break;
                case 5:
                    toast(I18n.t("quality") + ": Otomatis (terbaik)");
                    break;
            }
        }).show();
    }

    private void showSleepTimer() {
        String[] items = {"15 menit", "30 menit", "45 menit", "60 menit", I18n.t("cancel") + " timer"};
        dialogBuilder().setTitle(I18n.t("sleep_timer")).setItems(items, (d, which) -> {
            if (which == 4) {
                sleepAtMs = 0;
                toast(I18n.t("sleep_timer") + " " + I18n.t("cancel").toLowerCase(Locale.US));
            } else {
                int minutes = new int[]{15, 30, 45, 60}[which];
                sleepAtMs = System.currentTimeMillis() + minutes * 60000L;
                toast(I18n.t("sleep_timer") + ": " + minutes + " menit");
            }
            rebuildNowPlaying();
        }).show();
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
        lyricsBox = Ui.col(this);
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
        String synced = lyricsData.optString("synced");
        String plain = lyricsData.optString("plain");
        if (!synced.isEmpty()) {
            parseLrc(synced);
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
                    box.addView(Ui.text(this, source, 12, Ui.MUTED, false),
                            Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
                }
                updateActiveLyric(true);
                return;
            }
        }
        if (!plain.isEmpty()) {
            TextView t = Ui.text(this, plain, 17, Ui.TEXT, false);
            t.setLineSpacing(0, 1.35f);
            box.addView(t);
            String source = lyricsData.optString("source");
            if (!source.isEmpty()) {
                box.addView(Ui.text(this, source, 12, Ui.MUTED, false),
                        Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, 0));
            }
            return;
        }
        box.addView(errorView(I18n.t("no_lyrics"), null));
    }

    private void parseLrc(String lrc) {
        for (String raw : lrc.split("\n")) {
            String line = raw.trim();
            if (!line.startsWith("[")) continue;
            int close = line.indexOf(']');
            if (close < 0) continue;
            String stamp = line.substring(1, close);
            String text = line.substring(close + 1).trim();
            long ms = parseLrcStamp(stamp);
            if (ms < 0) continue;
            if (text.isEmpty()) text = "♪";
            TextView tv = Ui.text(this, text, 18, Ui.MUTED, true);
            tv.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
            lyricTimes.add(ms);
            lyricLines.add(tv);
        }
    }

    private long parseLrcStamp(String stamp) {
        try {
            String[] parts = stamp.split(":");
            if (parts.length != 2) return -1;
            long min = Long.parseLong(parts[0].trim());
            double sec = Double.parseDouble(parts[1].trim());
            return min * 60000 + (long) (sec * 1000);
        } catch (Exception e) {
            return -1;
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
            if (i == idx) {
                line.setTextColor(Ui.ACCENT);
                line.setTextSize(22);
            } else {
                line.setTextColor(Ui.MUTED);
                line.setTextSize(18);
            }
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

    // ---- Antrean ----
    private void buildQueueTab(LinearLayout body) {
        body.addView(Ui.text(this, I18n.t("now_playing"), 16, Ui.TEXT, true),
                Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        0, Ui.dp(this, 6), 0, Ui.dp(this, 6)));
        if (current != null) {
            body.addView(songRow(current, 0, () -> {
                npTab = "song";
                rebuildNowPlaying();
            }));
        }
        if (!userQueue.isEmpty()) {
            LinearLayout head = Ui.row(this);
            TextView t = Ui.text(this, I18n.t("your_queue"), 16, Ui.TEXT, true);
            LinearLayout.LayoutParams tp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
            tp.weight = 1;
            head.addView(t, tp);
            TextView clear = Ui.text(this, I18n.t("clear_queue"), 13, Ui.ACCENT, true);
            clear.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 10));
            clear.setOnClickListener(v -> {
                userQueue.clear();
                persistQueue();
                rebuildNowPlaying();
            });
            head.addView(clear);
            body.addView(head, Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 6)));
            for (int i = 0; i < userQueue.size(); i++) {
                final int idx = i;
                final Store.Song s = userQueue.get(i);
                LinearLayout wrap = Ui.row(this);
                View rowView = songRow(s, 0, () -> {
                    userQueue.remove(idx);
                    queue.add(qIndex + 1, s);
                    qIndex++;
                    startCurrent(true);
                });
                LinearLayout.LayoutParams rp = Ui.lp(0, ViewGroup.LayoutParams.WRAP_CONTENT);
                rp.weight = 1;
                wrap.addView(rowView, rp);
                wrap.addView(Ui.iconButton(this, "x", 20, Ui.MUTED, v -> {
                    userQueue.remove(idx);
                    persistQueue();
                    rebuildNowPlaying();
                }));
                body.addView(wrap);
            }
        }
        List<Store.Song> upcoming = new ArrayList<Store.Song>();
        for (int i = qIndex + 1; i < queue.size(); i++) upcoming.add(queue.get(i));
        if (!upcoming.isEmpty()) {
            body.addView(Ui.text(this, I18n.t("up_next_radio"), 16, Ui.TEXT, true),
                    Ui.lpM(ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0, Ui.dp(this, 18), 0, Ui.dp(this, 6)));
            for (int i = 0; i < upcoming.size(); i++) {
                final int target = qIndex + 1 + i;
                body.addView(songRow(upcoming.get(i), 0, () -> {
                    qIndex = target;
                    startCurrent(true);
                }));
            }
        } else if (userQueue.isEmpty()) {
            body.addView(errorView(I18n.t("empty_here"), null));
        }
    }

    // ---- Terkait ----
    private void buildRelatedTab(final LinearLayout body) {
        if (relatedData != null) {
            JSONArray sections = relatedData.optJSONArray("sections");
            if (sections != null && sections.length() > 0) {
                // Tutup NP saat item terkait diklik ditangani onItemClick (detail di bawah NP
                // tidak terlihat), jadi bungkus: klik kartu/baris menutup NP dulu.
                addSections(body, sections);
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
                toast(I18n.t("sleep_timer"));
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
                        // parse sekali untuk pratinjau di tab Lagu
                        String synced = lyricsData.optString("synced");
                        if (!synced.isEmpty()) parseLrc(synced);
                    }
                    updateActiveLyric(false);
                }
            }
        }
    };
}

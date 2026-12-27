package id.web.ariardn.azusamusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Tema, helper view, ikon vektor programmatic, dan pemuat cover async. */
public final class Ui {
    // ===== Token CSS web (styles.css :root + html[data-theme="light"]) =====
    // px CSS -> dp Android 1:1. Nama token sama dengan variabel CSS-nya.
    public static final int SP1 = 4, SP2 = 8, SP3 = 12, SP4 = 16, SP5 = 24;
    public static final int RADIUS = 8;       // --radius
    public static final int RADIUS_LG = 12;   // --radius-lg
    public static final int RADIUS_SM = 6;    // --radius-sm
    public static final int TOUCH = 44;       // --touch
    public static final int NAVM_H = 64;      // --navm-h
    public static final int PLAYER_H = 64;    // --player-h (mobile <=860px)
    public static final int DANGER = 0xFFE13300; // --danger
    public static final int ON_ACCENT = 0xFF000000; // --on-accent

    // Palet aktif (diisi apply()).
    public static int BG, MAIN, CARD, CARD_HOVER, ELEVATED, TEXT, MUTED, SUBDUED, BORDER;
    public static int ACCENT;       // --accent-bright
    public static int ACCENT_BASE;  // --accent
    public static int HOVER, HOVER_STRONG; // --hover / --hover-strong
    public static int PLAY_BG, PLAY_FG;    // --play-bg / --play-fg
    public static int CHIP_ON_BG, CHIP_ON_FG;
    public static int BAR_BG, BAR_FILL;    // --bar-bg / --bar-fill
    public static int LYRIC_DIM, LYRIC_PAST, LYRIC_NOW;
    public static boolean dark = true;
    // --accent-bright per data-accent; hijau terang memakai #1db954 (light) / #1ed760 (dark)
    public static final int[] ACCENTS = {
            0xFF1ED760, 0xFFA78BFA, 0xFFF472B6, 0xFF60A5FA, 0xFFFB923C, 0xFFF87171};
    // --accent per data-accent
    public static final int[] ACCENT_BASES = {
            0xFF1DB954, 0xFF8B5CF6, 0xFFEC4899, 0xFF3B82F6, 0xFFF97316, 0xFFEF4444};
    public static final String[] ACCENT_NAMES = {"green", "purple", "pink", "blue", "orange", "red"};

    public static void apply(String theme, String accent) {
        dark = !"light".equals(theme);
        if (dark) {
            BG = 0xFF000000; MAIN = 0xFF121212; CARD = 0xFF181818; CARD_HOVER = 0xFF282828;
            ELEVATED = 0xFF242424; TEXT = 0xFFFFFFFF; MUTED = 0xFFB3B3B3; SUBDUED = 0xFF8F8F8F;
            BORDER = 0xFF2A2A2A;
            HOVER = 0x14FFFFFF;        // hsla(0,0%,100%,.08)
            HOVER_STRONG = 0x24FFFFFF; // hsla(0,0%,100%,.14)
            PLAY_BG = 0xFFFFFFFF; PLAY_FG = 0xFF000000;
            CHIP_ON_BG = 0xFFFFFFFF; CHIP_ON_FG = 0xFF000000;
            BAR_BG = 0x47FFFFFF;       // hsla(0,0%,100%,.28)
            BAR_FILL = 0xFFFFFFFF;
            LYRIC_DIM = 0x61FFFFFF; LYRIC_PAST = 0xB8FFFFFF; LYRIC_NOW = 0xFFFFFFFF;
        } else {
            BG = 0xFFEBEBEB; MAIN = 0xFFFFFFFF; CARD = 0xFFF4F4F4; CARD_HOVER = 0xFFECECEC;
            ELEVATED = 0xFFE8E8E8; TEXT = 0xFF121212; MUTED = 0xFF5A5A5A; SUBDUED = 0xFF6F6F6F;
            BORDER = 0xFFDCDCDC;
            HOVER = 0x0D000000;        // rgba(0,0,0,.05)
            HOVER_STRONG = 0x17000000; // rgba(0,0,0,.09)
            PLAY_BG = 0xFF121212; PLAY_FG = 0xFFFFFFFF;
            CHIP_ON_BG = 0xFF121212; CHIP_ON_FG = 0xFFFFFFFF;
            BAR_BG = 0x2E000000;       // rgba(0,0,0,.18)
            BAR_FILL = 0xFF121212;
            LYRIC_DIM = 0x52000000; LYRIC_PAST = 0x8C000000; LYRIC_NOW = 0xFF121212;
        }
        ACCENT = ACCENTS[0]; ACCENT_BASE = ACCENT_BASES[0];
        for (int i = 0; i < ACCENT_NAMES.length; i++) {
            if (ACCENT_NAMES[i].equals(accent)) {
                ACCENT = ACCENTS[i]; ACCENT_BASE = ACCENT_BASES[i];
            }
        }
        if (!dark && ACCENT == ACCENTS[0]) { ACCENT = 0xFF1DB954; ACCENT_BASE = 0xFF169C46; }
    }

    static { apply("dark", "green"); }

    /** Warna dengan alpha fraksi 0..1 (pengganti rgba()/color-mix transparan). */
    public static int alpha(int color, float fraction) {
        int a = Math.round(255f * Math.max(0f, Math.min(1f, fraction)));
        return (a << 24) | (color & 0x00FFFFFF);
    }

    /** Campur dua warna opak: t=0 -> c1, t=1 -> c2 (color-mix in srgb). */
    public static int mix(int c1, int c2, float t) {
        int r = Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
        int g = Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
        int b = Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
        return Color.rgb(r, g, b);
    }

    // ===== Gradient CSS web (styles.css) =====
    // Helper terpusat: sudut CSS (0deg = ke atas, 90 = ke kanan,
    // 135 = TL->BR, 180 = ke bawah), stop fraksi atau stop dp tetap
    // (mis. fade 200px di #main), radius sudut, stroke opsional.

    /** hsl() CSS -> warna Android (h derajat, s/l fraksi 0..1). */
    public static int hsl(float h, float s, float l) {
        float c = (1f - Math.abs(2f * l - 1f)) * s;
        float x = c * (1f - Math.abs(((h / 60f) % 2f) - 1f));
        float m = l - c / 2f;
        float r, g, b;
        if (h < 60) { r = c; g = x; b = 0; }
        else if (h < 120) { r = x; g = c; b = 0; }
        else if (h < 180) { r = 0; g = c; b = x; }
        else if (h < 240) { r = 0; g = x; b = c; }
        else if (h < 300) { r = x; g = 0; b = c; }
        else { r = c; g = 0; b = x; }
        return Color.rgb(Math.round((r + m) * 255), Math.round((g + m) * 255),
                Math.round((b + m) * 255));
    }

    /** hueFrom() app.js persis: hash 31*h+charCode (int32) % 360. */
    public static int hueFrom(String seed) {
        String str = (seed == null || seed.isEmpty()) ? "home" : seed;
        int h = 0;
        for (int i = 0; i < str.length(); i++) h = 31 * h + str.charAt(i);
        return Math.abs(h % 360);
    }

    /** Drawable linear-gradient CSS. stops = fraksi 0..1 (null = rata);
     *  stopsDp = posisi stop dalam dp dari awal arah (null = pakai stops),
     *  untuk fade berpanjang tetap ala "var(--main-bg) 200px". */
    public static class CssGradient extends Drawable {
        private final float angleDeg;
        private final int[] colors;
        private final float[] stops;
        private final float[] stopsDp;
        private final float radiusPx;
        private final int strokeColor;
        private final float density;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CssGradient(Context c, float angleDeg, int[] colors, float[] stops,
                    float[] stopsDp, float radiusDp, int strokeColor) {
            this.angleDeg = angleDeg;
            this.colors = colors;
            this.stops = stops;
            this.stopsDp = stopsDp;
            this.density = c.getResources().getDisplayMetrics().density;
            this.radiusPx = radiusDp * density;
            this.strokeColor = strokeColor;
        }

        @Override public void draw(Canvas cv) {
            android.graphics.Rect b = getBounds();
            float w = b.width(), h = b.height();
            if (w <= 0 || h <= 0) return;
            double rad = Math.toRadians(angleDeg);
            // Arah CSS: 0deg menunjuk ke atas, searah jarum jam.
            float dx = (float) Math.sin(rad), dy = (float) -Math.cos(rad);
            float len = Math.abs(w * dx) + Math.abs(h * dy);
            float cx = b.left + w / 2f, cy = b.top + h / 2f;
            float x0 = cx - dx * len / 2f, y0 = cy - dy * len / 2f;
            float x1 = cx + dx * len / 2f, y1 = cy + dy * len / 2f;
            float[] pos = stops;
            if (stopsDp != null) {
                pos = new float[stopsDp.length];
                for (int i = 0; i < stopsDp.length; i++) {
                    pos[i] = stopsDp[i] < 0 ? 1f
                            : Math.min(1f, stopsDp[i] * density / len);
                }
            }
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new android.graphics.LinearGradient(
                    x0, y0, x1, y1, colors, pos,
                    android.graphics.Shader.TileMode.CLAMP));
            RectF r = new RectF(b.left, b.top, b.right, b.bottom);
            if (radiusPx > 0) cv.drawRoundRect(r, radiusPx, radiusPx, paint);
            else cv.drawRect(r, paint);
            paint.setShader(null);
            if (strokeColor != 0) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(Math.max(1f, density));
                paint.setColor(strokeColor);
                float inset = paint.getStrokeWidth() / 2f;
                RectF sr = new RectF(b.left + inset, b.top + inset,
                        b.right - inset, b.bottom - inset);
                if (radiusPx > 0) cv.drawRoundRect(sr, radiusPx, radiusPx, paint);
                else cv.drawRect(sr, paint);
            }
        }

        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {
            paint.setColorFilter(cf);
        }
        @Override public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }
    }

    /** linear-gradient(sudut, warna...) stop fraksi. */
    public static CssGradient css(Context c, float angleDeg, int[] colors,
                                  float[] stops, float radiusDp) {
        return new CssGradient(c, angleDeg, colors, stops, null, radiusDp, 0);
    }

    /** linear-gradient dengan stop berpanjang dp tetap (fade 200px). */
    public static CssGradient cssDp(Context c, float angleDeg, int[] colors,
                                    float[] stopsDp, float radiusDp) {
        return new CssGradient(c, angleDeg, colors, null, stopsDp, radiusDp, 0);
    }

    /** #main: linear-gradient(180deg, hsl(--tint,14%,13%), main-bg 200px);
     *  terang hsl(--tint,30%,88%) -> main-bg 280px. --tint dari hueFrom(key). */
    public static CssGradient mainGradient(Context c, String tintKey) {
        int hue = hueFrom(tintKey);
        int top = dark ? hsl(hue, 0.14f, 0.13f) : hsl(hue, 0.30f, 0.88f);
        float fade = dark ? 200f : 280f;
        return cssDp(c, 180, new int[]{top, MAIN, MAIN},
                new float[]{0f, fade, -1f}, 0);
    }

    /** .detail-head dua lapis: fade ke main-bg di atas
     *  hsl(--tint,40%,32%) -> hsl(--tint,18%,14%)
     *  (terang 50%/78% -> 30%/92%). */
    public static LayerDrawable detailGradient(Context c, String seed) {
        int hue = hueFrom(seed);
        int top = dark ? hsl(hue, 0.40f, 0.32f) : hsl(hue, 0.50f, 0.78f);
        int bottom = dark ? hsl(hue, 0.18f, 0.14f) : hsl(hue, 0.30f, 0.92f);
        return new LayerDrawable(new Drawable[]{
                css(c, 180, new int[]{top, bottom}, null, 0),
                css(c, 180, new int[]{Color.TRANSPARENT, MAIN}, null, 0)});
    }

    /** #topbar: linear-gradient(180deg, main-bg 72%, transparent). */
    public static CssGradient topbarGradient(Context c) {
        return css(c, 180, new int[]{alpha(MAIN, 0.72f), Color.TRANSPARENT},
                null, 0);
    }

    /** #nav-mobile: linear-gradient(0deg, bg 40%, bg 85% transparan). */
    public static CssGradient navGradient(Context c) {
        return css(c, 0, new int[]{BG, BG, alpha(BG, 0.85f)},
                new float[]{0f, 0.40f, 1f}, 0);
    }

    /** --liked-grad: 135deg #450af5, #8d67ab 48%, var(--accent). */
    public static CssGradient likedGradient(float radiusDp, Context c) {
        return css(c, 135, new int[]{0xFF450AF5, 0xFF8D67AB, ACCENT_BASE},
                new float[]{0f, 0.48f, 1f}, radiusDp);
    }

    /** .detail-ph / .pl-form-cover: 135deg #450af5, accent 55%, #c4efd9. */
    public static CssGradient detailPhGradient(float radiusDp, Context c) {
        return css(c, 135, new int[]{0xFF450AF5, ACCENT_BASE, 0xFFC4EFD9},
                new float[]{0f, 0.55f, 1f}, radiusDp);
    }

    /** .pl-pick-ph: 135deg #450af5, var(--accent) 70%. */
    public static CssGradient plPickPhGradient(float radiusDp, Context c) {
        return css(c, 135, new int[]{0xFF450AF5, ACCENT_BASE},
                new float[]{0f, 0.70f}, radiusDp);
    }

    /** .pl-form-cover.im (impor): 135deg #e13300, #ff8a00 50%, #ffd36b. */
    public static CssGradient importCoverGradient(float radiusDp, Context c) {
        return css(c, 135, new int[]{0xFFE13300, 0xFFFF8A00, 0xFFFFD36B},
                new float[]{0f, 0.50f, 1f}, radiusDp);
    }

    /** Miniplayer mobile: overlay rgba(18,18,18,.62) di atas
     *  rgb(--player-accent), ditambah sheen desktop
     *  linear-gradient(0deg, rgba(accent,0), rgba(accent,.20));
     *  radius 12, border teks 10%. */
    public static LayerDrawable miniGradient(Context c, int accent) {
        int base = mix(ELEVATED, accent, 0.42f);
        CssGradient sheen = new CssGradient(c, 0,
                new int[]{alpha(accent, 0f), alpha(accent, 0.20f)},
                new float[]{0f, 1f}, null, RADIUS_LG, alpha(TEXT, 0.10f));
        return new LayerDrawable(new Drawable[]{
                round(base, RADIUS_LG, c), sheen});
    }

    /** #nowplaying: linear-gradient(180deg, rgba(np-accent,.55),
     *  rgba(18,18,18,.9) 55%, #121212) di atas #121212. */
    public static LayerDrawable npGradient(Context c, int accent) {
        GradientDrawable base = new GradientDrawable();
        base.setColor(0xFF121212);
        return new LayerDrawable(new Drawable[]{base,
                css(c, 180, new int[]{alpha(accent, 0.55f),
                                alpha(0xFF121212, 0.90f), 0xFF121212},
                        new float[]{0f, 0.55f, 1f}, 0)});
    }

    /** #np-bg::after di atas cover blur:
     *  180deg rgba(0,0,0,.30), .45 40%, .70
     *  (terang .38 / .52 40% / .72). */
    public static CssGradient npBlurOverlay(Context c) {
        float a = dark ? 0.30f : 0.38f;
        float b = dark ? 0.45f : 0.52f;
        float d = dark ? 0.70f : 0.72f;
        return css(c, 180, new int[]{alpha(Color.BLACK, a),
                        alpha(Color.BLACK, b), alpha(Color.BLACK, d)},
                new float[]{0f, 0.40f, 1f}, 0);
    }

    /** #np-lyrics: linear-gradient(180deg, rgba(0,0,0,.15), rgba(0,0,0,.42))
     *  radius 12. */
    public static CssGradient lyricsGradient(Context c) {
        return css(c, 180, new int[]{alpha(Color.BLACK, 0.15f),
                alpha(Color.BLACK, 0.42f)}, null, RADIUS_LG);
    }

    /** .art-ph placeholder cover: 145deg #2a2a2a -> #1a1a1a
     *  (terang #e8e8e8 -> #d8d8d8). */
    public static CssGradient artPhGradient(Context c, float radiusDp) {
        return css(c, 145, dark
                ? new int[]{0xFF2A2A2A, 0xFF1A1A1A}
                : new int[]{0xFFE8E8E8, 0xFFD8D8D8}, null, radiusDp);
    }

    /** .skeleton shimmer: 90deg card 25%, card-hover 50%, card 75%,
     *  background-size 200% animasi 1.4s (sk). */
    public static class Skeleton extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private long startMs;
        public Skeleton(Context c) {
            super(c);
            startMs = android.os.SystemClock.uptimeMillis();
        }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float t = ((android.os.SystemClock.uptimeMillis() - startMs) % 1400) / 1400f;
            // background-position 0% -> 200%: jendela 200% bergeser kiri.
            float shift = -t * w;
            paint.setShader(new android.graphics.LinearGradient(
                    shift, 0, shift + 2 * w, 0,
                    new int[]{CARD, CARD, CARD_HOVER, CARD, CARD},
                    new float[]{0f, 0.125f, 0.25f, 0.375f, 1f},
                    android.graphics.Shader.TileMode.CLAMP));
            float r = dp(getContext(), RADIUS);
            cv.drawRoundRect(new RectF(0, 0, w, h), r, r, paint);
            paint.setShader(null);
            postInvalidateDelayed(50);
        }
    }

    public static Skeleton skeleton(Context c, int wDp, int hDp) {
        Skeleton v = new Skeleton(c);
        v.setLayoutParams(lp(wDp < 0 ? ViewGroup.LayoutParams.MATCH_PARENT
                : dp(c, wDp), dp(c, hDp)));
        return v;
    }

    private Ui() {}

    public static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    public static GradientDrawable round(int color, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static GradientDrawable roundStroke(int color, int stroke, float radiusDp, Context c) {
        GradientDrawable g = round(color, radiusDp, c);
        g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    public static GradientDrawable gradient(int c1, int c2, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{c1, c2});
        g.setCornerRadius(dp(c, radiusDp));
        return g;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    public static LinearLayout.LayoutParams lpM(int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(l, t, r, b);
        return p;
    }

    public static TextView text(Context c, String s, float sp, int color, boolean bold) {
        return textW(c, s, sp, color, bold ? 700 : 400);
    }

    // ===== Font Figtree (sama seperti web: Google Fonts wght 400..900) =====
    // Static per bobot dari variable font resmi (subset latin), dibundle di
    // assets/font/figtree-<bobot>.ttf; sumber base64 + lisensi OFL di
    // android/font/. Static dipakai supaya bobot persis di semua API >= 24
    // (variable font wght baru andal API 31+).
    private static final int[] FONT_WEIGHTS = {400, 500, 600, 700, 800, 900};
    private static final Typeface[] FONT_CACHE = new Typeface[FONT_WEIGHTS.length];

    /** Typeface Figtree bobot terdekat (400/500/600/700/800/900), di-cache.
     *  Gagal muat -> DEFAULT_BOLD/DEFAULT supaya UI tetap jalan. */
    public static Typeface font(Context c, int weight) {
        int idx = 0;
        for (int i = 0; i < FONT_WEIGHTS.length; i++) {
            if (Math.abs(FONT_WEIGHTS[i] - weight)
                    <= Math.abs(FONT_WEIGHTS[idx] - weight)) idx = i;
        }
        if (FONT_CACHE[idx] == null) {
            try {
                FONT_CACHE[idx] = Typeface.createFromAsset(c.getAssets(),
                        "font/figtree-" + FONT_WEIGHTS[idx] + ".ttf");
            } catch (Exception e) {
                FONT_CACHE[idx] = FONT_WEIGHTS[idx] >= 600
                        ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT;
            }
        }
        return FONT_CACHE[idx];
    }

    /** Terapkan Figtree ke semua TextView/EditText/Button di pohon view
     *  (dialog sistem, toast): tombol 700, teks bold lama 700, sisanya 400.
     *  Teks yang sudah Figtree dari textW tidak diubah bobotnya. */
    public static void applyFontTree(Context c, View v) {
        if (v instanceof TextView) {
            TextView t = (TextView) v;
            Typeface cur = t.getTypeface();
            boolean already = false;
            for (Typeface f : FONT_CACHE) if (f != null && f == cur) already = true;
            if (!already) {
                int w = (v instanceof android.widget.Button
                        || (cur != null && cur.isBold())) ? 700 : 400;
                t.setTypeface(font(c, w));
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                applyFontTree(c, g.getChildAt(i));
            }
        }
    }

    /** Teks Figtree bobot CSS (400/500/600/700/800/900) + letter-spacing body -0.01em. */
    public static TextView textW(Context c, String s, float sp, int color, int weight) {
        TextView t = new TextView(c);
        t.setText(s == null ? "" : s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setLetterSpacing(-0.01f);
        t.setTypeface(font(c, weight));
        return t;
    }

    /** Judul besar: letter-spacing rapat ala CSS (-0.03..-0.045em). */
    public static TextView heading(Context c, String s, float sp, int color, float trackingEm) {
        TextView t = textW(c, s, sp, color, 800);
        t.setLetterSpacing(trackingEm);
        return t;
    }

    public static TextView ellipsize(TextView t, int lines) {
        t.setMaxLines(lines);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** .pill-btn web: transparan + border teks 28%, padding 10x18, min-h 40, 13.5px/700.
     *  filled = .pill-btn.primary: --accent-bright teks --on-accent, padding 14x32, 15px. */
    public static TextView pill(Context c, String label, boolean filled, View.OnClickListener click) {
        TextView t = textW(c, label, filled ? 15f : 13.5f, filled ? ON_ACCENT : TEXT, 700);
        t.setGravity(Gravity.CENTER);
        if (filled) {
            t.setBackground(round(ACCENT, 999, c));
            t.setPadding(dp(c, 32), dp(c, 14), dp(c, 32), dp(c, 14));
        } else {
            t.setBackground(roundStroke(Color.TRANSPARENT, alpha(TEXT, 0.28f), 999, c));
            t.setPadding(dp(c, 18), dp(c, 10), dp(c, 18), dp(c, 10));
        }
        t.setMinHeight(dp(c, 40));
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    public static int chipOnBg() { return CHIP_ON_BG; }
    public static int chipOnFg() { return CHIP_ON_FG; }

    /** .chip web: padding 9x14, min-h 36, 13px/600 (aktif 700), bg --hover-strong. */
    public static TextView chip(Context c, String label, boolean selected, View.OnClickListener click) {
        TextView t = textW(c, label, 13, selected ? CHIP_ON_FG : TEXT, selected ? 700 : 600);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(selected ? CHIP_ON_BG : HOVER_STRONG, 999, c));
        t.setPadding(dp(c, 14), dp(c, 9), dp(c, 14), dp(c, 9));
        t.setMinHeight(dp(c, 36));
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    public static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, hDp)));
        return v;
    }

    public static int tintFrom(String seed, int alpha) {
        return Color.HSVToColor(alpha,
                new float[]{hueFrom(seed), 0.55f, dark ? 0.45f : 0.75f});
    }

    public static String fmtTime(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        return (s / 60) + ":" + String.format("%02d", s % 60);
    }

    // ---------- Ikon vektor programmatic ----------
    public static class Icon extends View {
        private final String name;
        private int color;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public Icon(Context c, String name, int color) {
            super(c);
            this.name = name;
            this.color = color;
        }

        public void setColor(int color) { this.color = color; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h);
            float x = (w - s) / 2f, y = (h - s) / 2f;
            paint.setColor(color);
            paint.setStrokeWidth(Math.max(2f, s * 0.09f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            Path p = new Path();
            float u = s / 24f; // grid 24
            switch (name) {
                case "play":
                    paint.setStyle(Paint.Style.FILL);
                    p.moveTo(x + 7 * u, y + 4 * u); p.lineTo(x + 20 * u, y + 12 * u);
                    p.lineTo(x + 7 * u, y + 20 * u); p.close(); cv.drawPath(p, paint); break;
                case "pause":
                    paint.setStyle(Paint.Style.FILL);
                    cv.drawRoundRect(new RectF(x + 6 * u, y + 4 * u, x + 10 * u, y + 20 * u), 2 * u, 2 * u, paint);
                    cv.drawRoundRect(new RectF(x + 14 * u, y + 4 * u, x + 18 * u, y + 20 * u), 2 * u, 2 * u, paint);
                    break;
                case "next": case "prev": {
                    paint.setStyle(Paint.Style.FILL);
                    boolean n = name.equals("next");
                    float a = n ? 5 : 19, b = n ? 15 : 9;
                    p.moveTo(x + a * u, y + 5 * u); p.lineTo(x + b * u, y + 12 * u);
                    p.lineTo(x + a * u, y + 19 * u); p.close(); cv.drawPath(p, paint);
                    float bx = n ? 16 : 6;
                    cv.drawRoundRect(new RectF(x + bx * u, y + 5 * u, x + (bx + 2.4f) * u, y + 19 * u), u, u, paint);
                    break;
                }
                case "home":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 4 * u, y + 11 * u); p.lineTo(x + 12 * u, y + 4 * u);
                    p.lineTo(x + 20 * u, y + 11 * u); p.moveTo(x + 6 * u, y + 9.5f * u);
                    p.lineTo(x + 6 * u, y + 20 * u); p.lineTo(x + 18 * u, y + 20 * u);
                    p.lineTo(x + 18 * u, y + 9.5f * u); cv.drawPath(p, paint); break;
                case "search":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(x + 10.5f * u, y + 10.5f * u, 6.5f * u, paint);
                    cv.drawLine(x + 15.5f * u, y + 15.5f * u, x + 21 * u, y + 21 * u, paint); break;
                case "chart":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 5 * u, y + 20 * u, x + 5 * u, y + 12 * u, paint);
                    cv.drawLine(x + 12 * u, y + 20 * u, x + 12 * u, y + 5 * u, paint);
                    cv.drawLine(x + 19 * u, y + 20 * u, x + 19 * u, y + 9 * u, paint); break;
                case "library":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 5 * u, y + 4 * u, x + 5 * u, y + 20 * u, paint);
                    cv.drawLine(x + 11 * u, y + 4 * u, x + 11 * u, y + 20 * u, paint);
                    p.moveTo(x + 16 * u, y + 5 * u); p.lineTo(x + 20 * u, y + 19 * u);
                    cv.drawPath(p, paint); break;
                case "sliders":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 4 * u, y + 8 * u, x + 20 * u, y + 8 * u, paint);
                    cv.drawLine(x + 4 * u, y + 16 * u, x + 20 * u, y + 16 * u, paint);
                    paint.setStyle(Paint.Style.FILL);
                    cv.drawCircle(x + 15 * u, y + 8 * u, 2.6f * u, paint);
                    cv.drawCircle(x + 9 * u, y + 16 * u, 2.6f * u, paint); break;
                case "heart": case "heart_fill": {
                    p.moveTo(x + 12 * u, y + 20 * u);
                    p.cubicTo(x + 4 * u, y + 14 * u, x + 3 * u, y + 8 * u, x + 6.5f * u, y + 5.5f * u);
                    p.cubicTo(x + 9 * u, y + 3.8f * u, x + 11.5f * u, y + 5 * u, x + 12 * u, y + 7 * u);
                    p.cubicTo(x + 12.5f * u, y + 5 * u, x + 15 * u, y + 3.8f * u, x + 17.5f * u, y + 5.5f * u);
                    p.cubicTo(x + 21 * u, y + 8 * u, x + 20 * u, y + 14 * u, x + 12 * u, y + 20 * u);
                    paint.setStyle(name.equals("heart_fill") ? Paint.Style.FILL : Paint.Style.STROKE);
                    cv.drawPath(p, paint); break;
                }
                case "shuffle":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 4 * u, y + 7 * u); p.cubicTo(x + 10 * u, y + 7 * u, x + 13 * u, y + 17 * u, x + 18 * u, y + 17 * u);
                    p.moveTo(x + 4 * u, y + 17 * u); p.cubicTo(x + 10 * u, y + 17 * u, x + 13 * u, y + 7 * u, x + 18 * u, y + 7 * u);
                    cv.drawPath(p, paint);
                    paint.setStyle(Paint.Style.FILL);
                    tri(cv, x + 17 * u, y + 4.5f * u, x + 21 * u, y + 7 * u, x + 17 * u, y + 9.5f * u);
                    tri(cv, x + 17 * u, y + 14.5f * u, x + 21 * u, y + 17 * u, x + 17 * u, y + 19.5f * u);
                    break;
                case "repeat":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 17 * u, y + 5 * u); p.lineTo(x + 20 * u, y + 8 * u); p.lineTo(x + 17 * u, y + 11 * u);
                    p.moveTo(x + 20 * u, y + 8 * u); p.lineTo(x + 8 * u, y + 8 * u);
                    p.cubicTo(x + 5 * u, y + 8 * u, x + 4 * u, y + 10 * u, x + 4 * u, y + 13 * u);
                    p.moveTo(x + 7 * u, y + 19 * u); p.lineTo(x + 4 * u, y + 16 * u); p.lineTo(x + 7 * u, y + 13 * u);
                    p.moveTo(x + 4 * u, y + 16 * u); p.lineTo(x + 16 * u, y + 16 * u);
                    p.cubicTo(x + 19 * u, y + 16 * u, x + 20 * u, y + 14 * u, x + 20 * u, y + 11 * u);
                    cv.drawPath(p, paint); break;
                case "queue":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 4 * u, y + 7 * u, x + 16 * u, y + 7 * u, paint);
                    cv.drawLine(x + 4 * u, y + 12 * u, x + 16 * u, y + 12 * u, paint);
                    cv.drawLine(x + 4 * u, y + 17 * u, x + 11 * u, y + 17 * u, paint);
                    paint.setStyle(Paint.Style.FILL);
                    tri(cv, x + 15 * u, y + 14 * u, x + 21 * u, y + 17.5f * u, x + 15 * u, y + 21 * u);
                    break;
                case "mic":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawRoundRect(new RectF(x + 9 * u, y + 3 * u, x + 15 * u, y + 14 * u), 3 * u, 3 * u, paint);
                    p.moveTo(x + 5 * u, y + 11 * u);
                    p.cubicTo(x + 5 * u, y + 17 * u, x + 8 * u, y + 19 * u, x + 12 * u, y + 19 * u);
                    p.cubicTo(x + 16 * u, y + 19 * u, x + 19 * u, y + 17 * u, x + 19 * u, y + 11 * u);
                    p.moveTo(x + 12 * u, y + 19 * u); p.lineTo(x + 12 * u, y + 22 * u);
                    cv.drawPath(p, paint); break;
                case "more":
                    paint.setStyle(Paint.Style.FILL);
                    cv.drawCircle(x + 12 * u, y + 5 * u, 1.9f * u, paint);
                    cv.drawCircle(x + 12 * u, y + 12 * u, 1.9f * u, paint);
                    cv.drawCircle(x + 12 * u, y + 19 * u, 1.9f * u, paint); break;
                case "plus":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 12 * u, y + 5 * u, x + 12 * u, y + 19 * u, paint);
                    cv.drawLine(x + 5 * u, y + 12 * u, x + 19 * u, y + 12 * u, paint); break;
                case "download":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 12 * u, y + 4 * u, x + 12 * u, y + 15 * u, paint);
                    p.moveTo(x + 6 * u, y + 10 * u); p.lineTo(x + 12 * u, y + 16 * u); p.lineTo(x + 18 * u, y + 10 * u);
                    p.moveTo(x + 5 * u, y + 20 * u); p.lineTo(x + 19 * u, y + 20 * u);
                    cv.drawPath(p, paint); break;
                case "share":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(x + 6 * u, y + 12 * u, 2.6f * u, paint);
                    cv.drawCircle(x + 18 * u, y + 5 * u, 2.6f * u, paint);
                    cv.drawCircle(x + 18 * u, y + 19 * u, 2.6f * u, paint);
                    cv.drawLine(x + 8.4f * u, y + 10.8f * u, x + 15.6f * u, y + 6.2f * u, paint);
                    cv.drawLine(x + 8.4f * u, y + 13.2f * u, x + 15.6f * u, y + 17.8f * u, paint); break;
                case "clock":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(x + 12 * u, y + 12 * u, 8.5f * u, paint);
                    cv.drawLine(x + 12 * u, y + 7 * u, x + 12 * u, y + 12 * u, paint);
                    cv.drawLine(x + 12 * u, y + 12 * u, x + 16 * u, y + 14 * u, paint); break;
                case "x":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawLine(x + 6 * u, y + 6 * u, x + 18 * u, y + 18 * u, paint);
                    cv.drawLine(x + 18 * u, y + 6 * u, x + 6 * u, y + 18 * u, paint); break;
                case "check":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 5 * u, y + 13 * u); p.lineTo(x + 10 * u, y + 18 * u); p.lineTo(x + 19 * u, y + 6 * u);
                    cv.drawPath(p, paint); break;
                case "bookmark": case "bookmark_fill":
                    p.moveTo(x + 7 * u, y + 4 * u); p.lineTo(x + 17 * u, y + 4 * u);
                    p.lineTo(x + 17 * u, y + 20 * u); p.lineTo(x + 12 * u, y + 15.5f * u);
                    p.lineTo(x + 7 * u, y + 20 * u); p.close();
                    paint.setStyle(name.equals("bookmark_fill") ? Paint.Style.FILL : Paint.Style.STROKE);
                    cv.drawPath(p, paint); break;
                case "chevron_up":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 5 * u, y + 15 * u); p.lineTo(x + 12 * u, y + 8 * u); p.lineTo(x + 19 * u, y + 15 * u);
                    cv.drawPath(p, paint); break;
                case "chevron_down":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 5 * u, y + 9 * u); p.lineTo(x + 12 * u, y + 16 * u); p.lineTo(x + 19 * u, y + 9 * u);
                    cv.drawPath(p, paint); break;
                case "chevron_left":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 15 * u, y + 5 * u); p.lineTo(x + 8 * u, y + 12 * u); p.lineTo(x + 15 * u, y + 19 * u);
                    cv.drawPath(p, paint); break;
                case "chevron_right":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 9 * u, y + 5 * u); p.lineTo(x + 16 * u, y + 12 * u); p.lineTo(x + 9 * u, y + 19 * u);
                    cv.drawPath(p, paint); break;
                case "note":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 9 * u, y + 18 * u); p.lineTo(x + 9 * u, y + 6 * u);
                    p.lineTo(x + 19 * u, y + 4 * u); p.lineTo(x + 19 * u, y + 16 * u);
                    cv.drawPath(p, paint);
                    paint.setStyle(Paint.Style.FILL);
                    cv.drawCircle(x + 6.5f * u, y + 18 * u, 2.8f * u, paint);
                    cv.drawCircle(x + 16.5f * u, y + 16 * u, 2.8f * u, paint); break;
                case "trash":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 5 * u, y + 7 * u); p.lineTo(x + 19 * u, y + 7 * u);
                    p.moveTo(x + 9 * u, y + 7 * u); p.lineTo(x + 9 * u, y + 4 * u); p.lineTo(x + 15 * u, y + 4 * u);
                    p.lineTo(x + 15 * u, y + 7 * u);
                    p.moveTo(x + 7 * u, y + 7 * u); p.lineTo(x + 8 * u, y + 20 * u); p.lineTo(x + 16 * u, y + 20 * u);
                    p.lineTo(x + 17 * u, y + 7 * u);
                    cv.drawPath(p, paint); break;
                case "edit":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 4 * u, y + 20 * u); p.lineTo(x + 5 * u, y + 15 * u);
                    p.lineTo(x + 16 * u, y + 4 * u); p.lineTo(x + 20 * u, y + 8 * u);
                    p.lineTo(x + 9 * u, y + 19 * u); p.close();
                    cv.drawPath(p, paint); break;
                case "logout":
                    paint.setStyle(Paint.Style.STROKE);
                    p.moveTo(x + 14 * u, y + 4 * u); p.lineTo(x + 6 * u, y + 4 * u);
                    p.lineTo(x + 6 * u, y + 20 * u); p.lineTo(x + 14 * u, y + 20 * u);
                    p.moveTo(x + 10 * u, y + 12 * u); p.lineTo(x + 20 * u, y + 12 * u);
                    p.moveTo(x + 16.5f * u, y + 8.5f * u); p.lineTo(x + 20 * u, y + 12 * u);
                    p.lineTo(x + 16.5f * u, y + 15.5f * u);
                    cv.drawPath(p, paint); break;
                case "user":
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(x + 12 * u, y + 8 * u, 4 * u, paint);
                    p.moveTo(x + 4.5f * u, y + 20 * u);
                    p.cubicTo(x + 6 * u, y + 15 * u, x + 9 * u, y + 14 * u, x + 12 * u, y + 14 * u);
                    p.cubicTo(x + 15 * u, y + 14 * u, x + 18 * u, y + 15 * u, x + 19.5f * u, y + 20 * u);
                    cv.drawPath(p, paint); break;
                default:
                    paint.setStyle(Paint.Style.STROKE);
                    cv.drawCircle(x + 12 * u, y + 12 * u, 8 * u, paint);
            }
        }

        private void tri(Canvas cv, float x1, float y1, float x2, float y2, float x3, float y3) {
            Path p = new Path();
            p.moveTo(x1, y1); p.lineTo(x2, y2); p.lineTo(x3, y3); p.close();
            cv.drawPath(p, paint);
        }
    }

    public static Icon icon(Context c, String name, int sizeDp, int color) {
        Icon i = new Icon(c, name, color);
        i.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        return i;
    }

    /** Tombol ikon sentuh --touch 44dp (ikon di tengah); .icon-btn web min 40px. */
    public static android.widget.FrameLayout iconButton(Context c, String name, int iconDp,
                                                        int color, View.OnClickListener click) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(c);
        f.setLayoutParams(lp(dp(c, TOUCH), dp(c, TOUCH)));
        Icon i = icon(c, name, iconDp, color);
        android.widget.FrameLayout.LayoutParams p = new android.widget.FrameLayout.LayoutParams(
                dp(c, iconDp), dp(c, iconDp), Gravity.CENTER);
        f.addView(i, p);
        if (click != null) f.setOnClickListener(click);
        return f;
    }

    /** Logo Azusa asli (web public/logo.svg): kotak hitam rounded,
     *  huruf A hijau (#1ed760) + segitiga play putih. */
    public static class Logo extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        public Logo(Context c) { super(c); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float s = Math.min(w, h);
            if (s <= 0) return;
            float x = (w - s) / 2f, y = (h - s) / 2f;
            float u = s / 512f; // viewBox logo.svg
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.BLACK);
            cv.drawRoundRect(new RectF(x, y, x + s, y + s), 112f * u, 112f * u, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setColor(0xFF1ED760);
            paint.setStrokeWidth(64f * u);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            Path a = new Path();
            a.moveTo(x + 116f * u, y + 416f * u);
            a.lineTo(x + 256f * u, y + 96f * u);
            a.lineTo(x + 396f * u, y + 416f * u);
            cv.drawPath(a, paint);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.WHITE);
            Path play = new Path();
            play.moveTo(x + 228f * u, y + 268f * u);
            play.lineTo(x + 228f * u, y + 356f * u);
            play.lineTo(x + 308f * u, y + 312f * u);
            play.close();
            cv.drawPath(play, paint);
        }
    }

    public static Logo logo(Context c, int sizeDp) {
        Logo v = new Logo(c);
        LinearLayout.LayoutParams p = lp(dp(c, sizeDp), dp(c, sizeDp));
        p.gravity = Gravity.CENTER_HORIZONTAL;
        v.setLayoutParams(p);
        return v;
    }

    // ---------- Cover ----------
    private static final LruCache<String, Bitmap> CACHE = new LruCache<String, Bitmap>(64);
    private static final ExecutorService IMG_POOL = Executors.newFixedThreadPool(4);
    private static final Handler MAIN_H = new Handler(Looper.getMainLooper());

    public static class Cover extends View {
        private Bitmap bmp;
        private boolean circle;
        private float radiusDp = 8;
        private String url;
        private Runnable onBitmapLoaded;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        public Cover(Context c) { super(c); }

        public void setCircle(boolean circle) { this.circle = circle; invalidate(); }
        public void setOnBitmapLoaded(Runnable r) { onBitmapLoaded = r; }
        public Bitmap bitmap() { return bmp; }

        /** Warna dominan cover ala coverAccentVar() app.js: sampel grid
         *  16x16, lewati near-black/near-white/abu, fallback rgb(80,80,80)
         *  bila cover datar/mono. Untuk --player-accent/--np-accent. */
        private Bitmap avgFor;
        private int avgCache;

        public int averageColor(int fallback) {
            if (bmp == null) return fallback;
            // Di-cache per bitmap: dulu dihitung ulang (scale 16x16 +
            // loop piksel di main thread) tiap refresh miniplayer.
            // Tetap Java karena piksel Bitmap memang native Android;
            // mengirim piksel ke Rust lewat JSON justru lebih mahal.
            if (avgFor == bmp) return avgCache;
            Bitmap small = Bitmap.createScaledBitmap(bmp, 16, 16, true);
            long r = 0, g = 0, b = 0;
            int count = 0;
            for (int y = 0; y < 16; y++) for (int x = 0; x < 16; x++) {
                int px = small.getPixel(x, y);
                if (Color.alpha(px) < 125) continue;
                int pr = Color.red(px), pg = Color.green(px), pb = Color.blue(px);
                int max = Math.max(pr, Math.max(pg, pb));
                int min = Math.min(pr, Math.min(pg, pb));
                if (max < 24 || min > 232 || max - min < 12) continue;
                r += pr; g += pg; b += pb; count++;
            }
            avgFor = bmp;
            avgCache = count == 0 ? Color.rgb(80, 80, 80)
                    : Color.rgb((int) (r / count), (int) (g / count),
                            (int) (b / count));
            return avgCache;
        }
        public void setRadiusDp(float r) { radiusDp = r; invalidate(); }

        public void load(String u) {
            if (u != null && u.equals(url) && bmp != null) return;
            url = u;
            bmp = (u == null || u.isEmpty()) ? null : CACHE.get(u);
            invalidate();
            if (bmp != null || u == null || u.isEmpty()) return;
            final String target = u;
            IMG_POOL.execute(new Runnable() {
                @Override public void run() {
                    Bitmap b = fetch(target);
                    if (b == null) return;
                    CACHE.put(target, b);
                    MAIN_H.post(new Runnable() {
                        @Override public void run() {
                            if (target.equals(url)) {
                                bmp = b; invalidate();
                                if (onBitmapLoaded != null) onBitmapLoaded.run();
                            }
                        }
                    });
                }
            });
        }

        private Bitmap fetch(String u) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(u).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", "AzusaMusic/1.0 Android");
                InputStream in = conn.getInputStream();
                Bitmap b = BitmapFactory.decodeStream(in);
                in.close();
                if (b != null && Math.max(b.getWidth(), b.getHeight()) > 640) {
                    float scale = 640f / Math.max(b.getWidth(), b.getHeight());
                    b = Bitmap.createScaledBitmap(b,
                            Math.max(1, Math.round(b.getWidth() * scale)),
                            Math.max(1, Math.round(b.getHeight() * scale)), true);
                }
                return b;
            } catch (Exception e) {
                return null;
            } finally {
                if (conn != null) conn.disconnect();
            }
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            Path clip = new Path();
            if (circle) {
                clip.addCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, Path.Direction.CW);
            } else {
                float r = dp(getContext(), radiusDp);
                clip.addRoundRect(new RectF(0, 0, w, h), r, r, Path.Direction.CW);
            }
            cv.save();
            cv.clipPath(clip);
            if (bmp != null) {
                // center-crop
                float scale = Math.max(w / bmp.getWidth(), h / bmp.getHeight());
                float dw = bmp.getWidth() * scale, dh = bmp.getHeight() * scale;
                cv.drawBitmap(bmp, null,
                        new RectF((w - dw) / 2f, (h - dh) / 2f, (w + dw) / 2f, (h + dh) / 2f), paint);
            } else {
                // .art-ph: linear-gradient(145deg,#2a2a2a,#1a1a1a), ikon 38% #6a6a6a
                // 145deg CSS: arah (sin145, -cos145) dari tengah.
                double rad = Math.toRadians(145);
                float dx = (float) Math.sin(rad), dy = (float) -Math.cos(rad);
                float len = Math.abs(w * dx) + Math.abs(h * dy);
                android.graphics.LinearGradient lg = new android.graphics.LinearGradient(
                        w / 2f - dx * len / 2f, h / 2f - dy * len / 2f,
                        w / 2f + dx * len / 2f, h / 2f + dy * len / 2f,
                        dark ? 0xFF2A2A2A : 0xFFE8E8E8,
                        dark ? 0xFF1A1A1A : 0xFFD8D8D8,
                        android.graphics.Shader.TileMode.CLAMP);
                paint.setStyle(Paint.Style.FILL);
                paint.setShader(lg);
                cv.drawRect(0, 0, w, h, paint);
                paint.setShader(null);
                float s = Math.min(w, h) * 0.38f;
                Icon note = new Icon(getContext(), "note", dark ? 0xFF6A6A6A : 0xFF8A8A8A);
                note.measure(View.MeasureSpec.makeMeasureSpec((int) s, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec((int) s, View.MeasureSpec.EXACTLY));
                note.layout(0, 0, (int) s, (int) s);
                cv.translate((w - s) / 2f, (h - s) / 2f);
                note.draw(cv);
            }
            cv.restore();
        }
    }

    public static Cover cover(Context c, String url, int sizeDp, boolean circle) {
        Cover v = new Cover(c);
        v.setLayoutParams(lp(dp(c, sizeDp), dp(c, sizeDp)));
        v.setCircle(circle);
        v.load(url);
        return v;
    }
}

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
import android.graphics.drawable.GradientDrawable;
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
    // Palet aktif (diisi apply()).
    public static int BG, MAIN, CARD, ELEVATED, TEXT, MUTED, BORDER, ACCENT;
    public static boolean dark = true;
    public static final int[] ACCENTS = {
            0xFF1ED760, 0xFFA78BFA, 0xFFF472B6, 0xFF60A5FA, 0xFFFB923C, 0xFFF87171};
    public static final String[] ACCENT_NAMES = {"green", "purple", "pink", "blue", "orange", "red"};

    public static void apply(String theme, String accent) {
        dark = !"light".equals(theme);
        if (dark) {
            BG = 0xFF000000; MAIN = 0xFF121212; CARD = 0xFF181818; ELEVATED = 0xFF242424;
            TEXT = 0xFFFFFFFF; MUTED = 0xFFB3B3B3; BORDER = 0xFF2A2A2A;
        } else {
            BG = 0xFFEBEBEB; MAIN = 0xFFFFFFFF; CARD = 0xFFF4F4F4; ELEVATED = 0xFFFFFFFF;
            TEXT = 0xFF121212; MUTED = 0xFF5A5A5A; BORDER = 0xFFD9D9D9;
        }
        ACCENT = ACCENTS[0];
        for (int i = 0; i < ACCENT_NAMES.length; i++)
            if (ACCENT_NAMES[i].equals(accent)) ACCENT = ACCENTS[i];
    }

    static { apply("dark", "green"); }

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
        TextView t = new TextView(c);
        t.setText(s == null ? "" : s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    public static TextView ellipsize(TextView t, int lines) {
        t.setMaxLines(lines);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    /** Tombol pill; filled=aksen teks hitam, else elevated teks utama. */
    public static TextView pill(Context c, String label, boolean filled, View.OnClickListener click) {
        TextView t = text(c, label, 14, filled ? Color.BLACK : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(filled ? ACCENT : ELEVATED, 999, c));
        t.setPadding(dp(c, 18), dp(c, 12), dp(c, 18), dp(c, 12));
        t.setMinHeight(dp(c, 48));
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    /** Warna aktif chip/segment ala web: putih teks hitam (gelap) / hitam teks putih (terang). */
    public static int chipOnBg() { return dark ? Color.WHITE : 0xFF121212; }
    public static int chipOnFg() { return dark ? Color.BLACK : Color.WHITE; }

    public static TextView chip(Context c, String label, boolean selected, View.OnClickListener click) {
        TextView t = text(c, label, 13, selected ? chipOnFg() : TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(round(selected ? chipOnBg() : ELEVATED, 999, c));
        t.setPadding(dp(c, 14), dp(c, 8), dp(c, 14), dp(c, 8));
        t.setMinHeight(dp(c, 40));
        if (click != null) t.setOnClickListener(click);
        return t;
    }

    public static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(lp(ViewGroup.LayoutParams.MATCH_PARENT, dp(c, hDp)));
        return v;
    }

    public static int tintFrom(String seed, int alpha) {
        int h = seed == null ? 0 : seed.hashCode();
        float hue = Math.abs(h % 360);
        return Color.HSVToColor(alpha, new float[]{hue, 0.55f, dark ? 0.45f : 0.75f});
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

    /** Tombol ikon sentuh min 48dp (ikon di tengah). */
    public static android.widget.FrameLayout iconButton(Context c, String name, int iconDp,
                                                        int color, View.OnClickListener click) {
        android.widget.FrameLayout f = new android.widget.FrameLayout(c);
        f.setLayoutParams(lp(dp(c, 48), dp(c, 48)));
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
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

        public Cover(Context c) { super(c); }

        public void setCircle(boolean circle) { this.circle = circle; invalidate(); }
        public void setRadiusDp(float r) { radiusDp = r; invalidate(); }

        public void load(String u) {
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
                            if (target.equals(url)) { bmp = b; invalidate(); }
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
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(ELEVATED);
                cv.drawRect(0, 0, w, h, paint);
                // ikon note sederhana di tengah
                float s = Math.min(w, h) * 0.42f;
                Icon note = new Icon(getContext(), "note", MUTED);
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

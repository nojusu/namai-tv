package lt.nojus.namai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

/** Colors and small view helpers. The palette matches the Observatorija dashboard. */
final class Ui {
    static final int DEFAULT_ACCENT = 0xFF5DD5FB;
    static final int BG = 0xFF11131C;
    static final int CARD = 0xFF1D1F29;
    static final int CARD_HIGH = 0xFF32343F;
    static final int TEXT = 0xFFE1E1EF;
    static final int MUTED = 0xFFC1C5DD;
    static final PathInterpolator EASE = new PathInterpolator(.23f, 1f, .32f, 1f);

    static int accent = DEFAULT_ACCENT;
    static int container = 0xFF004E61;
    static int onContainer = 0xFFB7EAFF;

    private Ui() {}

    static void setAccent(int color) {
        accent = color;
        if (color == DEFAULT_ACCENT) {
            container = 0xFF004E61;
            onContainer = 0xFFB7EAFF;
            return;
        }
        float[] hsv = new float[3];
        Color.colorToHSV(color, hsv);
        container = Color.HSVToColor(new float[] {hsv[0], Math.min(1f, hsv[1] * 1.4f), .38f});
        onContainer = Color.HSVToColor(new float[] {hsv[0], Math.min(.28f, hsv[1]), 1f});
    }

    static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable round(int color, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    /** The glow, with fine grain over it: without grain a TV shows the dark steps as bands. */
    static Drawable background(Context c) {
        return grain(c, glow(c));
    }

    static Drawable grain(Context c, Drawable under) {
        int size = 128;
        int[] grain = new int[size * size];
        java.util.Random random = new java.util.Random(7);
        for (int i = 0; i < grain.length; i++) {
            grain[i] = random.nextInt(7) << 24 | (random.nextBoolean() ? 0xFFFFFF : 0);
        }
        BitmapDrawable noise = new BitmapDrawable(c.getResources(),
                Bitmap.createBitmap(grain, size, size, Bitmap.Config.ARGB_8888));
        noise.setTileModeXY(Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        return new LayerDrawable(new Drawable[] {under, noise});
    }

    private static Drawable glow(Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        d.setGradientCenter(.92f, 0f);
        d.setGradientRadius(dp(c, 760));
        d.setColors(new int[] {mix(BG, container, .55f), BG});
        return d;
    }

    static int mix(int a, int b, float t) {
        return Color.rgb(
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    static TextView text(Context c, float sp, int color, boolean medium) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        t.setTypeface(Typeface.create(medium ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return t;
    }

    static ImageView icon(Context c, String mdi, String fallback, int color) {
        ImageView v = new ImageView(c);
        setIcon(v, mdi, fallback, color);
        return v;
    }

    static void setIcon(ImageView v, String mdi, String fallback, int color) {
        int id = iconId(v.getContext(), mdi);
        if (id == 0) id = iconId(v.getContext(), fallback);
        if (id == 0) {
            v.setImageDrawable(null);
            return;
        }
        Drawable d = v.getContext().getDrawable(id).mutate();
        d.setTint(color);
        v.setImageDrawable(d);
    }

    private static int iconId(Context c, String mdi) {
        if (mdi == null || mdi.isEmpty()) return 0;
        String name = mdi.startsWith("mdi:") ? mdi.substring(4) : mdi;
        return c.getResources().getIdentifier("mdi_" + name.replace('-', '_'), "drawable", c.getPackageName());
    }

    /** The owner turned animations off in the system settings. */
    static boolean still(Context c) {
        return android.provider.Settings.Global.getFloat(c.getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
    }

    static void clip(View v, final float radius) {
        v.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        v.setClipToOutline(true);
    }

    /** A short entrance, staggered by position. */
    static void rise(View v, int index) {
        v.setAlpha(0f);
        v.setTranslationY(dp(v.getContext(), 8));
        v.animate().alpha(1f).translationY(0f).setDuration(240).setStartDelay(Math.min(index, 6) * 25L)
                .setInterpolator(EASE).start();
    }
}

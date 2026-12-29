package lt.nojus.namai;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

import java.util.Random;

/** A calm sky for the part of the day and the weather. Dark enough for white text all over. */
final class Sky extends Drawable {
    private final Paint sky = new Paint(Paint.DITHER_FLAG);
    private final Paint light = new Paint(Paint.DITHER_FLAG);
    private final Paint star = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] colors;
    private final int glow;
    private final boolean stars;
    private final float density;

    Sky(Context c, String phase, String condition) {
        density = c.getResources().getDisplayMetrics().density;
        // Top, middle and bottom of the screen, then the sun or moon light.
        int[] base;
        switch (phase) {
            case "day": base = new int[] {0xFF1C4F7C, 0xFF1A3D60, 0xFF14263C, 0x2EFFE3A6}; break;
            case "dawn": base = new int[] {0xFF263B66, 0xFF553A5E, 0xFF6B3F46, 0x47FFB38A}; break;
            case "dusk": base = new int[] {0xFF20284F, 0xFF4B2E58, 0xFF6A3540, 0x47FF9A6B}; break;
            default: base = new int[] {0xFF0B1230, 0xFF0E1530, 0xFF11131C, 0x339FB8FF}; break;
        }
        float grey;
        switch (condition) {
            case "cloudy": case "fog": case "windy-variant": grey = .6f; break;
            case "rainy": case "snowy-rainy": case "hail": case "snowy": grey = .7f; break;
            case "pouring": case "lightning": case "lightning-rainy": case "exceptional": grey = .85f; break;
            case "partlycloudy": grey = .25f; break;
            default: grey = 0f;
        }
        boolean snow = condition.startsWith("snowy");
        boolean night = phase.equals("night");
        int[] cloud = night
                ? new int[] {snow ? 0xFF222A3D : 0xFF171C2A, snow ? 0xFF1C2333 : 0xFF141824, 0xFF11131C}
                : new int[] {snow ? 0xFF50617A : 0xFF33475C, snow ? 0xFF3A4960 : 0xFF263647, 0xFF182230};
        colors = new int[3];
        for (int i = 0; i < 3; i++) colors[i] = Ui.mix(base[i], cloud[i], grey);
        glow = Math.round((base[3] >>> 24) * (1 - grey)) << 24 | (base[3] & 0xFFFFFF);
        stars = night && grey < .5f;
    }

    @Override
    protected void onBoundsChange(Rect b) {
        if (b.isEmpty()) return;
        sky.setShader(new LinearGradient(0, 0, 0, b.height(), colors, null, Shader.TileMode.CLAMP));
        light.setShader(new RadialGradient(b.width() * .86f, 0, b.width() * .55f,
                glow, glow & 0xFFFFFF, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        canvas.drawRect(b, sky);
        if (stars) {
            Random random = new Random(11);
            for (int i = 0; i < 90; i++) {
                float x = random.nextFloat() * b.width();
                float y = random.nextFloat() * random.nextFloat() * b.height() * .9f;
                star.setColor((40 + random.nextInt(120)) << 24 | 0xDDE6FF);
                canvas.drawCircle(x, y, density * (.4f + random.nextFloat() * .5f), star);
            }
        }
        canvas.drawRect(b, light);
    }

    @Override
    public void setAlpha(int alpha) {}

    @Override
    public void setColorFilter(ColorFilter filter) {}

    @Override
    public int getOpacity() {
        return PixelFormat.OPAQUE;
    }
}

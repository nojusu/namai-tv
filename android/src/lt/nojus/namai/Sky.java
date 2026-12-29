package lt.nojus.namai;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.Random;

/**
 * A living landscape for the part of the day and the weather: sun, the moon in its real phase, stars, clouds,
 * rain, snow, fog and storms. Everything slow is made once; draw() only moves it and allocates nothing.
 */
final class Sky {
    private static final int SPRITE_W = 384;
    private static final int SPRITE_H = 176;

    private final int w;
    private final int h;
    private final float d;
    /** Every part has its own numbers, so two skies differ in color and weather but not in shape. */
    private Random random = new Random(1);
    private final boolean night;
    private final Paint back = new Paint(Paint.DITHER_FLAG);
    private final Paint top = new Paint(Paint.DITHER_FLAG);
    private final Paint sprite = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF box = new RectF();

    // Sun or moon
    final boolean disc;
    final float discX;
    final float discY;
    /** Where it is drawn: on the way from the previous sky while one turns into the other. */
    private float drawnX;
    private float drawnY;
    private final Paint halo = new Paint(Paint.DITHER_FLAG);
    private final Paint rays = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Path ray;
    private Bitmap moon;

    private final float[] stars; // x, y, radius, speed, offset
    private final Bitmap[] cloudArt;
    private final float[] clouds; // x, y, width, speed, alpha, picture
    private final Bitmap[] fogArt;
    private final float fog;
    private final Bitmap hills;

    private final float[][] drops; // per layer: x, y
    private final float[][] lines;
    private final float slant;
    private final float rain;
    private final Bitmap flake;
    private final float[] flakes; // x, y, size, speed, sway
    private final boolean storm;
    private Path bolt;
    private long boltAt = -1;
    private final boolean windy;
    private final int wind;

    /** wind 0..2, azimuth of the sun in degrees. */
    Sky(String phase, String condition, int wind, float azimuth, long now, int width, int height, float density) {
        w = width;
        h = height;
        d = density;
        this.wind = wind;
        night = phase.equals("night");
        boolean dawn = phase.equals("dawn");
        boolean dusk = phase.equals("dusk");

        boolean snow = condition.startsWith("snowy");
        storm = condition.startsWith("lightning") || condition.equals("exceptional");
        rain = condition.equals("pouring") || condition.equals("lightning-rainy") ? 1f
                : condition.equals("rainy") ? .55f : condition.equals("snowy-rainy") || condition.equals("hail") ? .35f : 0f;
        fog = condition.equals("fog") ? 1f : rain > 0 ? .3f : 0f;
        windy = condition.startsWith("windy");
        boolean overcast = condition.equals("cloudy") || condition.equals("windy-variant") || fog == 1f;
        boolean partly = condition.equals("partlycloudy") || condition.equals("windy");

        int[] clear = night ? new int[] {0xFF040A22, 0xFF0C1C4A, 0xFF27407A}
                : dawn ? new int[] {0xFF243B7D, 0xFF99507F, 0xFFF39B6D}
                : dusk ? new int[] {0xFF1B2560, 0xFF80397A, 0xFFEE7447}
                : new int[] {0xFF14549F, 0xFF337FC6, 0xFF8FC4EA};
        int[] dull = storm ? (night ? new int[] {0xFF07090F, 0xFF121726, 0xFF20283A} : new int[] {0xFF161C29, 0xFF2A3344, 0xFF4B586A})
                : snow ? (night ? new int[] {0xFF141C33, 0xFF27345A, 0xFF4C5C86} : new int[] {0xFF4C637D, 0xFF6C839C, 0xFFA9BACB})
                : rain > 0 ? (night ? new int[] {0xFF080D18, 0xFF121B2C, 0xFF223047} : new int[] {0xFF24384C, 0xFF3A5268, 0xFF668096})
                : night ? new int[] {0xFF0B101C, 0xFF182136, 0xFF2C3853} : new int[] {0xFF3D566E, 0xFF587188, 0xFF8DA2B4};
        float grey = storm || snow || rain > 0 || overcast ? (dawn || dusk ? .68f : 1f) : partly ? .12f : 0f;
        int[] sky = new int[3];
        for (int i = 0; i < 3; i++) sky[i] = mix(clear[i], dull[i], grey);
        back.setShader(new LinearGradient(0, 0, 0, h * .86f, sky, new float[] {0f, .5f, 1f}, Shader.TileMode.CLAMP));
        // The clock and the weather stay readable in front of white clouds.
        top.setShader(new LinearGradient(0, 0, 0, h * .5f, night ? 0x33000000 : 0x3D06101E, 0x0006101E, Shader.TileMode.CLAMP));

        // Sun or moon
        disc = grey < .5f;
        float across = Math.max(0f, Math.min(1f, (azimuth - 60) / 240f));
        discX = w * (night ? .56f : .36f + .34f * across);
        discY = h * (night ? .16f : dawn || dusk ? .66f : .17f);
        drawnX = discX;
        drawnY = discY;
        float r = w * (dawn || dusk ? .42f : night ? .16f : .30f);
        int glow = night ? 0x66B9CCFF : dawn ? 0xB3FFC38F : dusk ? 0xB3FF9560 : 0xBFFFEFC0;
        halo.setShader(new RadialGradient(0, 0, r, new int[] {glow, mixAlpha(glow, .35f), glow & 0xFFFFFF},
                new float[] {0f, .3f, 1f}, Shader.TileMode.CLAMP));
        if (night) {
            moon = moon(now);
        } else {
            rays.setShader(new RadialGradient(0, 0, r * 1.5f, dawn || dusk ? 0x2EFFD9A8 : 0x38FFF6D8, 0x00FFF6D8,
                    Shader.TileMode.CLAMP));
            ray = new Path();
            for (int i = 0; i < 9; i++) {
                double a = Math.PI * 2 * i / 9 + random.nextFloat() * .3;
                double half = .05 + random.nextFloat() * .09;
                ray.moveTo(0, 0);
                ray.lineTo((float) Math.cos(a - half) * r * 1.5f, (float) Math.sin(a - half) * r * 1.5f);
                ray.lineTo((float) Math.cos(a + half) * r * 1.5f, (float) Math.sin(a + half) * r * 1.5f);
                ray.close();
            }
        }

        random = new Random(2);
        stars = new float[night && grey < .5f ? 170 * 5 : 0];
        for (int i = 0; i < stars.length; i += 5) {
            stars[i] = random.nextFloat() * w;
            stars[i + 1] = random.nextFloat() * h * .78f;
            float size = random.nextFloat();
            stars[i + 2] = d * (.45f + size * size * size * 1.1f);
            stars[i + 3] = .5f + random.nextFloat() * 2f;
            stars[i + 4] = random.nextFloat() * 6.28f;
        }

        // Clouds
        int light = night ? 0xFF56689A : dawn ? 0xFFFFCDB2 : dusk ? 0xFFFFB48C : 0xFFFFFFFF;
        int dark = night ? 0xFF1B2748 : dawn ? 0xFF8F5F8C : dusk ? 0xFF6B3F76 : 0xFFA9C2DB;
        if (grey >= .5f) {
            int heavyLight = night ? 0xFF35415C : storm ? 0xFF667284 : rain > 0 ? 0xFF8C9DAE : snow ? 0xFFDCE5EE : 0xFFC4D0DB;
            int heavyDark = night ? 0xFF101624 : storm ? 0xFF1D2430 : rain > 0 ? 0xFF3C4C5C : snow ? 0xFF8194A8 : 0xFF6D8092;
            light = mix(light, heavyLight, grey);
            dark = mix(dark, heavyDark, grey);
        }
        int count = storm || rain > 0 || snow ? 12 : overcast ? 12 : partly ? 6 : 0;
        cloudArt = new Bitmap[count == 0 ? 0 : 3];
        for (int i = 0; i < cloudArt.length; i++) cloudArt[i] = cloud(100 + i * 17, light, dark, grey >= .5f ? .34f : .46f);
        random = new Random(3);
        clouds = new float[count * 6];
        for (int i = 0; i < count; i++) {
            float near = (i + 1f) / count;
            float cw = w * (grey >= .5f ? .62f + .4f * random.nextFloat() : .26f + .26f * near);
            clouds[i * 6] = (i + random.nextFloat() * .7f) * (w + cw) / count * 1.0f + (i % 2) * w * .5f;
            clouds[i * 6 + 1] = grey >= .5f ? h * (-.22f + .42f * random.nextFloat()) : h * (.02f + .40f * random.nextFloat());
            clouds[i * 6 + 2] = cw;
            clouds[i * 6 + 3] = d * (3.5f + 6f * near) * (1 + wind * 1.6f + (windy ? 2.2f : 0));
            clouds[i * 6 + 4] = grey >= .5f ? .85f : .6f + .3f * near;
            clouds[i * 6 + 5] = i % 3;
        }
        fogArt = new Bitmap[fog > 0 ? 2 : 0];
        int mist = night ? 0xFF55627C : mix(sky[2], 0xFFFFFFFF, .35f);
        for (int i = 0; i < fogArt.length; i++) fogArt[i] = cloud(300 + i * 5, mist, mist, .25f);

        hills = hills(sky[2], snow);

        // Rain: far, middle and near
        slant = .06f + wind * .13f;
        int layers = rain > 0 ? 3 : 0;
        drops = new float[layers][];
        lines = new float[layers][];
        for (int i = 0; i < layers; i++) {
            random = new Random(10 + i);
            int n = Math.round((i == 0 ? 190 : i == 1 ? 120 : 46) * (.35f + rain));
            drops[i] = new float[n * 2];
            lines[i] = new float[n * 4];
            for (int k = 0; k < drops[i].length; k += 2) {
                drops[i][k] = random.nextFloat();
                drops[i][k + 1] = random.nextFloat();
            }
        }
        random = new Random(4);
        flakes = new float[snow || condition.equals("hail") ? (condition.equals("snowy") ? 190 : 90) * 5 : 0];
        for (int i = 0; i < flakes.length; i += 5) {
            float near = random.nextFloat();
            flakes[i] = random.nextFloat();
            flakes[i + 1] = random.nextFloat();
            flakes[i + 2] = d * (2f + near * near * 7f);
            flakes[i + 3] = d * (16 + near * 42) * (condition.equals("hail") ? 7 : 1);
            flakes[i + 4] = random.nextFloat() * 6.28f;
        }
        flake = flakes.length > 0 ? flake() : null;
        line.setStrokeCap(Paint.Cap.ROUND);
    }

    // ---------------------------------------------------------------- drawing

    void place(float x, float y) {
        drawnX = x;
        drawnY = y;
    }

    void draw(Canvas c, double t) {
        c.drawRect(0, 0, w, h, back);
        for (int i = 0; i < stars.length; i += 5) {
            float shine = .5f + .5f * (float) Math.sin(t * stars[i + 3] + stars[i + 4]);
            fill.setColor((int) (70 + 185 * shine) << 24 | 0xE6EDFF);
            c.drawCircle(stars[i], stars[i + 1], stars[i + 2], fill);
        }
        if (stars.length > 0) shootingStar(c, t);
        if (disc) disc(c, t);
        clouds(c, t, 0, clouds.length / 12 * 6);
        float flash = storm ? lightning(c, t) : 0;
        clouds(c, t, clouds.length / 12 * 6, clouds.length);
        if (flash > 0) {
            fill.setColor(Math.round(105 * flash) << 24 | 0xDDE6FF);
            c.drawRect(0, 0, w, h, fill);
        }
        sprite.setAlpha(255);
        box.set(0, h - hills.getHeight(), w, h);
        c.drawBitmap(hills, null, box, sprite);
        for (int i = 0; i < fogArt.length * 3; i++) {
            float fw = w * 1.5f;
            float x = mod(i * w * .55f + t * d * (5 + i * 2.2f) * (i % 2 == 0 ? 1 : -1), w + fw) - fw;
            sprite.setAlpha(Math.round(fog * (i < 3 ? 190 : 150)));
            float y = h * (.46f + .085f * i);
            box.set(x, y, x + fw, y + h * .42f);
            c.drawBitmap(fogArt[i % fogArt.length], null, box, sprite);
        }
        rain(c, t);
        snow(c, t);
        if (windy) wind(c, t);
        c.drawRect(0, 0, w, h * .5f, top);
    }

    private void disc(Canvas c, double t) {
        c.save();
        c.translate(drawnX, drawnY);
        float pulse = 1 + .035f * (float) Math.sin(t * .7);
        c.save();
        c.scale(pulse, pulse);
        float reach = w * .42f;
        c.drawRect(-reach, -reach, reach, reach, halo);
        c.restore();
        if (night) {
            float r = h * .055f;
            sprite.setAlpha(255);
            box.set(-r, -r, r, r);
            c.drawBitmap(moon, null, box, sprite);
        } else {
            c.save();
            c.rotate((float) (t * 2.2 % 360));
            c.drawPath(ray, rays);
            c.restore();
            fill.setColor(discY > h * .4f ? 0xFFFFE0B0 : 0xFFFFF9E6);
            c.drawCircle(0, 0, h * (discY > h * .4f ? .062f : .046f), fill);
        }
        c.restore();
    }

    private void shootingStar(Canvas c, double t) {
        long n = (long) (t / 17);
        double at = (t - n * 17 - 4 - noise(n, 3) * 8) / .8;
        if (at < 0 || at > 1) return;
        float x = w * (.25f + .5f * noise(n, 1)) + (float) at * w * .22f;
        float y = h * (.05f + .25f * noise(n, 2)) + (float) at * h * .16f;
        float fade = (float) Math.sin(at * Math.PI);
        for (int i = 0; i < 5; i++) {
            line.setStrokeWidth(d * (1.7f - i * .3f));
            line.setColor(Math.round(230 * fade * (1 - i * .2f)) << 24 | 0xFFFFFF);
            c.drawLine(x - i * w * .012f, y - i * h * .0155f, x - (i + 1) * w * .012f, y - (i + 1) * h * .0155f, line);
        }
    }

    private void clouds(Canvas c, double t, int from, int to) {
        for (int i = from; i < to; i += 6) {
            float cw = clouds[i + 2];
            float x = mod(clouds[i] + t * clouds[i + 3], w + cw) - cw;
            sprite.setAlpha(Math.round(255 * clouds[i + 4]));
            box.set(x, clouds[i + 1], x + cw, clouds[i + 1] + cw * SPRITE_H / SPRITE_W);
            c.drawBitmap(cloudArt[(int) clouds[i + 5]], null, box, sprite);
        }
    }

    /** One soft flash at a time, never a flicker. Returns its strength. */
    private float lightning(Canvas c, double t) {
        long n = (long) (t / 9);
        double at = t - n * 9 - 1 - noise(n, 5) * 6;
        if (at < 0 || at > 1) return 0;
        if (boltAt != n) {
            boltAt = n;
            Random r = new Random(n * 31 + 7);
            bolt = new Path();
            float x = w * (.2f + .6f * r.nextFloat());
            float y = h * .26f;
            bolt.moveTo(x, y);
            while (y < h * .8f) {
                x += (r.nextFloat() - .5f) * w * .05f;
                y += h * (.03f + .05f * r.nextFloat());
                bolt.lineTo(x, y);
                if (r.nextFloat() < .25f) {
                    float side = r.nextFloat() < .5f ? -1 : 1;
                    bolt.lineTo(x + side * w * .035f, y + h * .07f);
                    bolt.lineTo(x + side * w * .05f, y + h * .13f);
                    bolt.moveTo(x, y);
                }
            }
        }
        float power = (float) Math.exp(-at * 5);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(d * 6);
        line.setColor(Math.round(80 * power) << 24 | 0xA9BEFF);
        c.drawPath(bolt, line);
        line.setStrokeWidth(d * 1.8f);
        line.setColor(Math.round(255 * power) << 24 | 0xF4F7FF);
        c.drawPath(bolt, line);
        return power;
    }

    private void rain(Canvas c, double t) {
        for (int i = 0; i < drops.length; i++) {
            float near = i / 2f;
            float length = h * (.035f + .06f * near);
            float speed = h * (.75f + .75f * near);
            float[] from = drops[i];
            float[] out = lines[i];
            for (int k = 0, o = 0; k < from.length; k += 2, o += 4) {
                float y = mod(from[k + 1] * (h + length) + t * speed, h + length);
                float x = mod(from[k] * w * 1.3f + y * slant, w * 1.3f) - w * .15f;
                out[o] = x;
                out[o + 1] = y;
                out[o + 2] = x - length * slant;
                out[o + 3] = y - length;
            }
            line.setStrokeWidth(d * (.6f + .7f * near));
            line.setColor((int) (70 + 70 * near) << 24 | 0xD3E4F5);
            c.drawLines(out, 0, out.length, line);
        }
    }

    private void snow(Canvas c, double t) {
        for (int i = 0; i < flakes.length; i += 5) {
            float size = flakes[i + 2];
            float y = mod(flakes[i + 1] * (h + size) + t * flakes[i + 3], h + size) - size;
            float x = mod(flakes[i] * w * 1.1f + t * d * wind * 22 + Math.sin(t * .6 + flakes[i + 4]) * d * 14, w * 1.1f) - w * .05f;
            sprite.setAlpha((int) Math.min(240, 90 + size / d * 17));
            box.set(x, y, x + size, y + size);
            c.drawBitmap(flake, null, box, sprite);
        }
    }

    private void wind(Canvas c, double t) {
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(d);
        for (int i = 0; i < 9; i++) {
            double cycle = t * (.16 + .05 * noise(i, 1)) + noise(i, 2);
            long n = (long) cycle;
            float at = (float) (cycle - n);
            float x = w * (-.35f + 1.5f * at);
            float y = h * (.12f + .68f * noise(i * 91 + n, 4));
            line.setColor(Math.round(95 * (float) Math.sin(at * Math.PI)) << 24 | 0xFFFFFF);
            float px = x;
            float py = y;
            for (int k = 1; k <= 10; k++) {
                float nx = x + w * .024f * k;
                float ny = y + (float) Math.sin(k * .5 + t * 1.5 + i) * h * .008f;
                c.drawLine(px, py, nx, ny, line);
                px = nx;
                py = ny;
            }
        }
    }

    // ---------------------------------------------------------------- pictures made once

    /** Two rows of hills with spruces. */
    private Bitmap hills(int horizon, boolean snow) {
        int hh = Math.round(h * .30f);
        Bitmap b = Bitmap.createBitmap(w, hh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        random = new Random(5);
        for (int row = 0; row < 3; row++) {
            int ground = snow ? mix(horizon, night ? 0xFF7F8FB5 : 0xFFF1F6FB, .25f + row * .2f)
                    : mix(horizon, night ? 0xFF050912 : 0xFF0E1C22, .35f + row * .27f);
            int trees = mix(horizon, night ? 0xFF04070E : 0xFF0C1A1D, .42f + row * .24f);
            Path hill = new Path();
            hill.moveTo(0, hh);
            float step = w / 60f;
            for (int i = 0; i <= 60; i++) hill.lineTo(i * step, ground(row, i * step, hh));
            hill.lineTo(w, hh);
            hill.close();
            Path wood = new Path();
            for (float x = 0; x < w; x += w * (.0045f + .003f * row) * (.6f + random.nextFloat())) {
                if (noise2(x / w * 7 + row * 9, row) < .46f - row * .04f) continue;
                float y = ground(row, x, hh) + hh * .02f;
                float tall = hh * (.09f + .06f * row) * (.6f + .8f * random.nextFloat());
                float half = tall * .2f;
                for (int k = 0; k < 3; k++) {
                    float up = y - tall * (k * .27f);
                    float s = 1 - k * .25f;
                    wood.moveTo(x - half * s, up);
                    wood.lineTo(x, up - tall * .48f);
                    wood.lineTo(x + half * s, up);
                    wood.close();
                }
            }
            p.setColor(trees);
            c.drawPath(wood, p);
            p.setColor(ground);
            c.drawPath(hill, p);
        }
        return b;
    }

    private float ground(int row, float x, int hh) {
        double a = x / w * Math.PI * 2;
        double wave = Math.sin(a * (.8 + row * .35) + row * 2.1) * .11 + Math.sin(a * (2.1 + row * .4) + row) * .045;
        return hh * (float) (.36 + row * .22 + wave);
    }

    /** A soft cloud, lit from above. */
    private static Bitmap cloud(int seed, int light, int dark, float cut) {
        int[] px = new int[SPRITE_W * SPRITE_H];
        for (int y = 0; y < SPRITE_H; y++) {
            float v = (y + .5f) / SPRITE_H * 2 - 1;
            for (int x = 0; x < SPRITE_W; x++) {
                float u = (x + .5f) / SPRITE_W * 2 - 1;
                // Flatter below than above, and nothing at the edges.
                float vv = v > .25f ? (v - .25f) * 1.9f + .25f : v;
                float shape = 1 - (u * u * 1.05f + vv * vv * 1.15f);
                if (shape <= 0) continue;
                float n = 0;
                float size = .5f;
                float scale = 2.6f;
                for (int o = 0; o < 5; o++) {
                    n += size * noise2(u * scale * 2 + 20 + seed, v * scale + 20 + o * 7);
                    size *= .5f;
                    scale *= 2;
                }
                float a = Math.max(0, Math.min(1, (n * 1.35f + shape * .55f - cut - .42f) * 3f));
                a = a * a * (3 - 2 * a) * Math.min(1, shape * 4);
                if (a <= 0) continue;
                float lit = Math.max(0, Math.min(1, .62f - v * .55f + (n - .5f) * .9f));
                px[y * SPRITE_W + x] = Math.round(a * 255) << 24 | mix(dark, light, lit) & 0xFFFFFF;
            }
        }
        return Bitmap.createBitmap(px, SPRITE_W, SPRITE_H, Bitmap.Config.ARGB_8888);
    }

    /** The moon as it is lit tonight, seen from the northern half of the world. */
    private static Bitmap moon(long now) {
        double phase = (now / 86400000d - 10962.76) / 29.530588;
        phase -= Math.floor(phase);
        double edge = Math.cos(phase * 2 * Math.PI);
        int size = 160;
        int[] px = new int[size * size];
        for (int y = 0; y < size; y++) {
            double v = (y + .5) / size * 2 - 1;
            for (int x = 0; x < size; x++) {
                double u = (x + .5) / size * 2 - 1;
                double r = Math.sqrt(u * u + v * v);
                if (r >= 1) continue;
                double limit = Math.sqrt(1 - v * v);
                double lit = phase < .5 ? u - edge * limit : -edge * limit - u;
                float shine = (float) Math.max(.07, Math.min(1, lit * 9 + .5));
                float spots = noise2((float) u * 2.4f + 9, (float) v * 2.4f + 9) * .6f
                        + noise2((float) u * 6 + 30, (float) v * 6 + 30) * .4f;
                int color = mix(0xFFB4BDD2, 0xFFFDFBF2, Math.max(0, Math.min(1, spots * 2 - .3f)));
                float a = shine * (float) Math.min(1, (1 - r) * size / 3);
                px[y * size + x] = Math.round(a * 255) << 24 | color & 0xFFFFFF;
            }
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
    }

    private static Bitmap flake() {
        int size = 32;
        int[] px = new int[size * size];
        for (int i = 0; i < px.length; i++) {
            double r = Math.hypot(i % size - 15.5, i / size - 15.5) / 16;
            double a = Math.max(0, 1 - r);
            px[i] = (int) (255 * Math.min(1, a * 1.7)) << 24 | 0xFFFFFF;
        }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888);
    }

    // ---------------------------------------------------------------- numbers

    private static float mod(double v, float m) {
        double r = v % m;
        return (float) (r < 0 ? r + m : r);
    }

    /** A fixed "random" number from 0 to 1. */
    private static float noise(long a, long b) {
        long x = a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL;
        x = (x ^ x >>> 29) * 0xBF58476D1CE4E5B9L;
        return ((x ^ x >>> 32) & 0xFFFFFF) / (float) 0x1000000;
    }

    private static float noise2(float x, float y) {
        int ix = (int) Math.floor(x);
        int iy = (int) Math.floor(y);
        float fx = x - ix;
        float fy = y - iy;
        fx = fx * fx * (3 - 2 * fx);
        fy = fy * fy * (3 - 2 * fy);
        float a = noise(ix, iy) + (noise(ix + 1, iy) - noise(ix, iy)) * fx;
        float b = noise(ix, iy + 1) + (noise(ix + 1, iy + 1) - noise(ix, iy + 1)) * fx;
        return a + (b - a) * fy;
    }

    private static int mix(int a, int b, float t) {
        int out = 0xFF;
        for (int s = 16; s >= 0; s -= 8) {
            int p = a >> s & 255;
            out = out << 8 | Math.round(p + ((b >> s & 255) - p) * t);
        }
        return out;
    }

    private static int mixAlpha(int color, float t) {
        return Math.round((color >>> 24) * t) << 24 | color & 0xFFFFFF;
    }
}

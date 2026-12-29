package lt.nojus.namai;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;

import org.json.JSONObject;

/** Shows a Sky and moves it while it is on the screen. A changed sky grows out of the one before it. */
final class SkyView extends View {
    private static final long FRAME_MS = 33;

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            invalidate();
        }
    };
    private boolean asked;
    /** The home screen's sky. The weather page starts from it, so opening it changes no background. */
    private static Sky shared;
    private static int sharedWidth;

    private String wanted = "";
    private volatile int making;
    private Sky sky;
    /** The sky that is turning into this one, how far that is, and when it was last drawn. */
    private Sky before;
    private float done;
    private long last;
    /** Waits for the present change to end, so nothing ever jumps. */
    private Sky after;
    private String phase = "night";
    private String condition = "";
    private int wind;
    private int azimuth = 180;
    /** Faster changes where the sky follows the remote. */
    boolean quick;

    SkyView(Context c) {
        super(c);
    }

    void show(String phase, JSONObject weather) {
        this.phase = phase;
        condition = weather == null ? "" : weather.optString("condition");
        wind = weather == null ? 0 : weather.optInt("wind");
        azimuth = weather == null ? 180 : weather.optInt("azimuth", 180);
        asked = true;
        make();
    }

    private void make() {
        final int w = getWidth();
        final int h = getHeight();
        if (w == 0 || h == 0) return;
        // The sun moves on in steps of 15 degrees, about once an hour.
        String key = phase + condition + wind + "/" + (phase.equals("night") ? 0 : azimuth / 15) + "/" + w + "x" + h;
        if (key.equals(wanted)) return;
        wanted = key;
        final int id = ++making;
        final String p = phase;
        final String c = condition;
        final int air = wind;
        final int sun = azimuth;
        final float density = getResources().getDisplayMetrics().density;
        new Thread() {
            @Override
            public void run() {
                final Sky made = new Sky(p, c, air, sun, System.currentTimeMillis(), w, h, density);
                post(new Runnable() {
                    @Override
                    public void run() {
                        if (id == making) swap(made);
                    }
                });
            }
        }.start();
    }

    private void swap(Sky next) {
        if (!quick) {
            shared = next;
            sharedWidth = getWidth();
        }
        if (sky == null) {
            sky = next;
            setAlpha(0f);
            animate().alpha(1f).setDuration(400).start();
        } else if (Ui.still(getContext())) {
            sky = next;
        } else if (before != null) {
            after = next;
        } else {
            turn(next);
        }
        invalidate();
    }

    private void turn(Sky next) {
        before = sky;
        sky = next;
        done = 0;
        last = android.os.SystemClock.uptimeMillis();
    }

    /** From 0 to 1 while one sky turns into the other. */
    private float progress(long now) {
        // Added up, so hurrying on to a waiting sky changes the speed and not the picture.
        done += (now - last) / (after != null ? 320f : quick ? 750f : 2600f);
        last = now;
        return done >= 1 ? 1 : done * done * (3 - 2 * done);
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (sky == null && shared != null && sharedWidth == w) sky = shared;
        if (asked) make();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (sky == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        double t = now / 1000d;
        float p = before == null ? 1 : progress(now);
        if (p >= 1 && before != null) {
            before = null;
            if (after != null) {
                turn(after);
                after = null;
                p = 0;
            }
        }
        if (before == null) {
            // The same sky may have been moved by another page.
            sky.place(sky.discX, sky.discY);
            sky.draw(canvas, t);
        } else {
            if (before.disc && sky.disc) {
                // One sun travels, instead of one fading out and another in.
                float x = before.discX + (sky.discX - before.discX) * p;
                float y = before.discY + (sky.discY - before.discY) * p;
                before.place(x, y);
                sky.place(x, y);
            }
            before.draw(canvas, t);
            int layer = canvas.saveLayerAlpha(0, 0, getWidth(), getHeight(), Math.round(255 * p), Canvas.ALL_SAVE_FLAG);
            sky.draw(canvas, t);
            canvas.restoreToCount(layer);
        }
        // Not called while another app covers the window, so nothing moves then.
        removeCallbacks(frame);
        if (getWindowVisibility() == VISIBLE && !Ui.still(getContext())) postDelayed(frame, before == null ? FRAME_MS : 8);
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) invalidate();
    }

    @Override
    public boolean hasOverlappingRendering() {
        return true;
    }
}

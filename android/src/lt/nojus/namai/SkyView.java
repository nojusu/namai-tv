package lt.nojus.namai;

import android.content.Context;
import android.graphics.Canvas;
import android.view.View;

import org.json.JSONObject;

/** Shows a Sky and moves it while it is on the screen. A changed sky fades in. */
final class SkyView extends View {
    private static final long FRAME_MS = 33;

    private final Runnable frame = new Runnable() {
        @Override
        public void run() {
            invalidate();
        }
    };
    private boolean asked;
    private String wanted = "";
    private volatile int making;
    private Sky sky;
    private String phase = "night";
    private String condition = "";
    private int wind;
    private int azimuth = 180;
    /** Shorter fades where the sky follows the remote. */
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

    private void swap(final Sky next) {
        animate().cancel();
        if (sky == null) setAlpha(0f);
        animate().alpha(0f).setDuration(sky == null ? 0 : quick ? 160 : 500).withEndAction(new Runnable() {
            @Override
            public void run() {
                sky = next;
                invalidate();
                animate().alpha(1f).setDuration(quick ? 380 : 1100).withEndAction(null).start();
            }
        }).start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        if (asked) make();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (sky == null) return;
        sky.draw(canvas, android.os.SystemClock.uptimeMillis() / 1000d);
        // Not called while another app covers the window, so nothing moves then.
        removeCallbacks(frame);
        if (getWindowVisibility() == VISIBLE) postDelayed(frame, FRAME_MS);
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

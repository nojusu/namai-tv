package lt.nojus.namai;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.net.Uri;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayDeque;

/** Shows Home Assistant's messages over whatever app is open. */
public class NoticeService extends Service {
    private static final int TYPE_APPLICATION_OVERLAY = 2038; // API 26
    private static final int MAX_QUEUE = 5;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<JSONObject> queue = new ArrayDeque<>();
    private Api api;
    private Thread loop;
    private Thread camera;
    private FrameLayout shown;

    static void start(Context c) {
        if (!Api.paired(c)) return;
        try {
            // API 26, missing from the SDK this is compiled with.
            Context.class.getMethod("startForegroundService", Intent.class)
                    .invoke(c, new Intent(c, NoticeService.class));
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w("NamaiTV", "Messages are off", e);
        }
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, notification());
        api = new Api(this);
        loop = new Loop();
        loop.start();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        loop.interrupt();
        ui.removeCallbacksAndMessages(null);
        queue.clear();
        remove();
        super.onDestroy();
    }

    /** Android requires one for a service that keeps running. */
    private Notification notification() {
        Notification.Builder b;
        try {
            Class<?> channel = Class.forName("android.app.NotificationChannel");
            Object made = channel.getConstructor(String.class, CharSequence.class, int.class)
                    .newInstance("run", getString(R.string.app_name), 1);
            NotificationManager.class.getMethod("createNotificationChannel", channel)
                    .invoke(getSystemService(NOTIFICATION_SERVICE), made);
            b = Notification.Builder.class.getConstructor(Context.class, String.class).newInstance(this, "run");
        } catch (ReflectiveOperationException e) {
            b = new Notification.Builder(this);
        }
        return b.setSmallIcon(R.drawable.mdi_home_heart).setContentTitle(getString(R.string.app_name)).build();
    }

    private final class Loop extends Thread {
        @Override
        public void run() {
            long last = -1;
            int fails = 0;
            while (!isInterrupted()) {
                try {
                    Api.Reply r = api.get("notices" + (last < 0 ? "" : "?after=" + last), 40000, false);
                    if (r.code == 401) {
                        stopSelf();
                        return;
                    }
                    if (r.code != 200) throw new IOException("HTTP " + r.code);
                    fails = 0;
                    JSONObject answer = new JSONObject(r.text());
                    last = answer.getLong("last");
                    final JSONArray items = answer.getJSONArray("items");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            for (int i = 0; i < items.length(); i++) {
                                if (items.optJSONObject(i) != null) add(items.optJSONObject(i));
                            }
                        }
                    });
                } catch (IOException | JSONException e) {
                    try {
                        Thread.sleep(Math.min(15, 1 << Math.min(++fails, 4)) * 1000L);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }
    }

    private void add(JSONObject notice) {
        // Nobody sees it while the TV is off, and later it would be old news.
        if (!((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) return;
        if (!Settings.canDrawOverlays(this)) {
            Log.w("NamaiTV", "Not allowed to draw over other apps");
            return;
        }
        if (queue.size() < MAX_QUEUE) queue.add(notice);
        if (shown == null) next();
    }

    private void next() {
        JSONObject notice = queue.poll();
        if (notice == null) return;
        shown = new FrameLayout(this);
        shown.setClipChildren(false);
        final View card = card(notice);
        int gap = Ui.dp(this, 32);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(this, 340), -2);
        // Room for the shadow and the slide.
        cp.setMargins(gap, gap, gap, gap);
        shown.addView(card, cp);
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, -2, TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.END;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(shown, p);
        } catch (RuntimeException e) {
            Log.w("NamaiTV", "Could not show a message", e);
            shown = null;
            queue.clear();
            return;
        }
        card.setAlpha(0f);
        card.setTranslationX(gap);
        card.animate().alpha(1f).translationX(0f).setDuration(320).setInterpolator(Ui.EASE).start();
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                card.animate().alpha(0f).translationX(Ui.dp(NoticeService.this, 20)).setDuration(200)
                        .withEndAction(new Runnable() {
                            @Override
                            public void run() {
                                remove();
                                next();
                            }
                        }).start();
            }
        }, Math.max(3, Math.min(120, notice.optInt("duration", 8))) * 1000L);
    }

    private void remove() {
        if (camera != null) camera.interrupt();
        camera = null;
        if (shown != null) {
            try {
                ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(shown);
            } catch (RuntimeException ignored) {
                // Already gone.
            }
        }
        shown = null;
    }

    private View card(JSONObject notice) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        float radius = Ui.dp(this, 22);
        card.setBackground(Ui.round(0xF51D1F29, radius));
        Ui.clip(card, radius);
        card.setElevation(Ui.dp(this, 10));

        String cam = notice.isNull("camera") ? "" : notice.optString("camera");
        if (!cam.isEmpty()) {
            ImageView picture = new ImageView(this);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.setBackgroundColor(Ui.CARD_HIGH);
            card.addView(picture, -1, Ui.dp(this, 191));
            camera = new Camera(cam, picture);
            camera.start();
        }

        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);
        int pad = Ui.dp(this, 16);
        line.setPadding(pad, pad, pad, pad);
        FrameLayout badge = new FrameLayout(this);
        badge.setBackground(Ui.round(Ui.container, Ui.dp(this, 21)));
        badge.addView(Ui.icon(this, notice.optString("icon"), cam.isEmpty() ? "bell" : "cctv", Ui.onContainer),
                new FrameLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22), Gravity.CENTER));
        line.addView(badge, Ui.dp(this, 42), Ui.dp(this, 42));

        LinearLayout words = new LinearLayout(this);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(Ui.dp(this, 14), 0, 0, 0);
        String title = notice.optString("title");
        if (!title.isEmpty()) {
            TextView t = Ui.text(this, 16, Ui.TEXT, true);
            t.setText(title);
            t.setPadding(0, 0, 0, Ui.dp(this, 5));
            words.addView(t);
        }
        TextView t = Ui.text(this, 14, title.isEmpty() ? Ui.TEXT : Ui.MUTED, false);
        t.setSingleLine(false);
        t.setMaxLines(4);
        t.setLineSpacing(0, 1.15f);
        t.setText(notice.optString("message"));
        words.addView(t);
        line.addView(words, new LinearLayout.LayoutParams(0, -2, 1f));
        card.addView(line);
        return card;
    }

    /** About one picture a second while the message is shown. */
    private final class Camera extends Thread {
        private final String id;
        private final ImageView into;

        Camera(String id, ImageView into) {
            this.id = id;
            this.into = into;
        }

        @Override
        public void run() {
            while (!isInterrupted()) {
                Bitmap b = null;
                try {
                    Api.Reply r = api.get("camera/" + Uri.encode(id) + "?width=720", 12000, false);
                    if (r.code == 200) b = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                } catch (IOException ignored) {
                    // The previous picture stays.
                }
                final Bitmap picture = b;
                if (picture != null) {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            into.setImageBitmap(picture);
                        }
                    });
                }
                try {
                    Thread.sleep(picture == null ? 2000 : 700);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }
}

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
import android.view.KeyEvent;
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

/** Shows Home Assistant's messages and the camera picked for the remote over whatever app is open. */
public class NoticeService extends Service {
    private static final int TYPE_APPLICATION_OVERLAY = 2038; // API 26
    private static final int MAX_QUEUE = 5;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<JSONObject> queue = new ArrayDeque<>();
    private Api api;
    private Thread loop;
    private Thread camera;
    private FrameLayout shown;
    /** Waits to take the shown message away. */
    private Runnable close;
    private static NoticeService current;
    private FrameLayout corner;
    private Thread cornerCamera;

    static void start(Context c) {
        start(c, false);
    }

    /** The camera and its corner as set in Home Assistant, or null. */
    static JSONObject pip(Context c) {
        String text = Api.prefs(c).getString("pip", "");
        try {
            return text.isEmpty() ? null : new JSONObject(text);
        } catch (JSONException e) {
            return null;
        }
    }

    static void togglePip(Context c) {
        if (current != null) current.togglePip();
        else start(c, true);
    }

    private static void start(Context c, boolean pip) {
        if (!Api.paired(c)) return;
        try {
            // API 26, missing from the SDK this is compiled with.
            Context.class.getMethod("startForegroundService", Intent.class)
                    .invoke(c, new Intent(c, NoticeService.class).putExtra("pip", pip));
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
        current = this;
        loop = new Loop();
        loop.start();
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        if (i != null && i.getBooleanExtra("pip", false)) togglePip();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        loop.interrupt();
        ui.removeCallbacksAndMessages(null);
        close = null;
        queue.clear();
        remove();
        closePip();
        current = null;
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
            String version = Updater.version(NoticeService.this);
            int fails = 0;
            while (!isInterrupted()) {
                try {
                    String app = KeyService.app;
                    Api.Reply r = api.get("notices?version=" + version + (app == null ? "" : "&app=" + app) + (last < 0 ? "" : "&after=" + last), 40000, false);
                    if (r.code == 401) {
                        stopSelf();
                        return;
                    }
                    if (r.code != 200) throw new IOException("HTTP " + r.code);
                    fails = 0;
                    JSONObject answer = new JSONObject(r.text());
                    last = answer.getLong("last");
                    String pip = answer.isNull("pip") ? "" : answer.optString("pip");
                    if (!pip.equals(Api.prefs(NoticeService.this).getString("pip", ""))) {
                        Api.prefs(NoticeService.this).edit().putString("pip", pip).commit();
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                closePip();
                            }
                        });
                    }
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
        if (notice.optBoolean("update")) {
            Updater.start(getApplicationContext(), api);
            return;
        }
        if (!notice.isNull("open")) {
            Intent app = Apps.intent(this, notice.optString("open"));
            if (app != null) startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        // Nobody sees it while the TV is off, and later it would be old news.
        if (!((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) {
            answer(notice, -1);
            return;
        }
        if (notice.optBoolean("learn")) {
            closePip();
            startActivity(new Intent(this, ButtonActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            Log.w("NamaiTV", "Not allowed to draw over other apps");
            answer(notice, -1);
            return;
        }
        if (queue.size() < MAX_QUEUE) queue.add(notice);
        else answer(notice, -1);
        if (shown == null) next();
    }

    private void togglePip() {
        if (corner != null) {
            closePip();
            return;
        }
        JSONObject pip = pip(this);
        if (pip == null || !Settings.canDrawOverlays(this)) return;
        String size = pip.optString("size");
        int width = Ui.dp(this, size.equals("small") ? 240 : size.equals("large") ? 440 : 330);
        String where = pip.optString("corner");
        int gap = Ui.dp(this, 24);
        final FrameLayout card = new FrameLayout(this);
        float radius = Ui.dp(this, 18);
        card.setBackground(Ui.round(Ui.CARD, radius));
        Ui.clip(card, radius);
        card.setElevation(Ui.dp(this, 10));
        // Seen until the first picture comes.
        card.addView(Ui.icon(this, "cctv", "cctv", Ui.MUTED),
                new FrameLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34), Gravity.CENTER));
        ImageView picture = new ImageView(this);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(picture, new FrameLayout.LayoutParams(-1, -1));
        corner = new FrameLayout(this);
        corner.setClipChildren(false);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(width, width * 9 / 16);
        cp.setMargins(gap, gap, gap, gap);
        corner.addView(card, cp);
        if (!addOverlay(corner, (where.startsWith("top") ? Gravity.TOP : Gravity.BOTTOM)
                | (where.endsWith("left") ? Gravity.START : Gravity.END), false)) {
            corner = null;
            return;
        }
        card.setAlpha(0f);
        card.setScaleX(.95f);
        card.setScaleY(.95f);
        card.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(200).setInterpolator(Ui.EASE).start();
        cornerCamera = new Camera(pip.optString("camera"), picture, 960, 150);
        cornerCamera.start();
    }

    private void closePip() {
        if (cornerCamera != null) cornerCamera.interrupt();
        cornerCamera = null;
        // Gone for the button at once, so pressing it again while this fades opens a new one.
        final FrameLayout old = corner;
        corner = null;
        if (old == null) return;
        if (!((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) {
            // Nothing moves while the screen is off, and it must not be there when it comes back.
            removeOverlay(old);
            return;
        }
        old.getChildAt(0).animate().alpha(0f).scaleX(.97f).scaleY(.97f).setDuration(120).setInterpolator(Ui.EASE)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        removeOverlay(old);
                    }
                }).start();
    }

    /** Only a question takes the remote from the app below. */
    private boolean addOverlay(View v, int gravity, boolean asks) {
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(-2, -2, TYPE_APPLICATION_OVERLAY,
                (asks ? WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        p.gravity = gravity;
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).addView(v, p);
            return true;
        } catch (RuntimeException e) {
            Log.w("NamaiTV", "Could not draw over other apps", e);
            return false;
        }
    }

    private void removeOverlay(View v) {
        try {
            ((WindowManager) getSystemService(WINDOW_SERVICE)).removeView(v);
        } catch (RuntimeException ignored) {
            // Already gone.
        }
    }

    private void next() {
        final JSONObject notice = queue.poll();
        if (notice == null) return;
        final boolean asks = asks(notice);
        final long since = android.os.SystemClock.uptimeMillis();
        shown = new FrameLayout(this) {
            @Override
            public boolean dispatchKeyEvent(KeyEvent e) {
                // A press meant for the app below must not answer a question that just appeared.
                if (android.os.SystemClock.uptimeMillis() - since < 500) return true;
                if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                    if (e.getAction() == KeyEvent.ACTION_UP) finish(notice, -1);
                    return true;
                }
                return super.dispatchKeyEvent(e);
            }
        };
        shown.setClipChildren(false);
        final View card = card(notice);
        int gap = Ui.dp(this, 32);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Ui.dp(this, 340), -2);
        // Room for the shadow and the slide.
        cp.setMargins(gap, gap, gap, gap);
        shown.addView(card, cp);
        if (!addOverlay(shown, Gravity.TOP | Gravity.END, asks)) {
            shown = null;
            answer(notice, -1);
            for (JSONObject waiting : queue) answer(waiting, -1);
            queue.clear();
            return;
        }
        card.setAlpha(0f);
        card.setTranslationX(gap);
        card.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(Ui.EASE).start();
        if (asks) shown.requestFocus();
        close = new Runnable() {
            @Override
            public void run() {
                finish(notice, -1);
            }
        };
        ui.postDelayed(close, Math.max(3, Math.min(120, notice.optInt("duration", 8))) * 1000L);
    }

    private static boolean asks(JSONObject notice) {
        JSONArray buttons = notice.optJSONArray("buttons");
        return buttons != null && buttons.length() > 0;
    }

    /** Takes the message away, answered with a button or not (-1). */
    private void finish(JSONObject notice, int button) {
        if (close == null) return; // Already going.
        ui.removeCallbacks(close);
        close = null;
        answer(notice, button);
        shown.getChildAt(0).animate().alpha(0f).translationX(Ui.dp(this, 20)).setDuration(160)
                .setInterpolator(Ui.EASE)
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        remove();
                        next();
                    }
                }).start();
    }

    private void answer(JSONObject notice, final int button) {
        if (!asks(notice)) return;
        final long id = notice.optLong("id");
        new Thread() {
            @Override
            public void run() {
                try {
                    api.post("answer", new JSONObject().put("id", id).put("button", button));
                } catch (IOException | JSONException e) {
                    Log.w("NamaiTV", "Answer not sent", e);
                }
            }
        }.start();
    }

    private View buttons(final JSONObject notice) {
        JSONArray names = notice.optJSONArray("buttons");
        LinearLayout row = new LinearLayout(this);
        int pad = Ui.dp(this, 14);
        row.setPadding(pad, 0, pad, pad);
        row.setClipToPadding(false);
        row.setClipChildren(false);
        for (int i = 0; i < names.length(); i++) {
            final int index = i;
            Tile tile = new Tile(this, 14);
            tile.setColor(Ui.CARD_HIGH);
            TextView t = Ui.text(this, 14, Ui.TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setText(names.optString(i));
            tile.addView(t, new FrameLayout.LayoutParams(-1, -1));
            tile.setContentDescription(names.optString(i));
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    finish(notice, index);
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, Ui.dp(this, 42), 1f);
            if (i > 0) p.leftMargin = Ui.dp(this, 10);
            row.addView(tile, p);
        }
        return row;
    }

    private void remove() {
        if (camera != null) camera.interrupt();
        camera = null;
        if (shown != null) removeOverlay(shown);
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
            camera = new Camera(cam, picture, 720, 700);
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
        if (asks(notice)) card.addView(buttons(notice));
        return card;
    }

    /** New pictures while they are looked at. */
    private final class Camera extends Thread {
        private final String id;
        private final ImageView into;

        private final int width;
        private final int pause;

        Camera(String id, ImageView into, int width, int pause) {
            this.width = width;
            this.pause = pause;
            this.id = id;
            this.into = into;
        }

        @Override
        public void run() {
            while (!isInterrupted()) {
                if (!((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) {
                    // The TV was turned off with the camera open.
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            if (cornerCamera == Camera.this) closePip();
                        }
                    });
                    return;
                }
                Bitmap b = null;
                try {
                    Api.Reply r = api.get("camera/" + Uri.encode(id) + "?width=" + width, 12000, false);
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
                    Thread.sleep(picture == null ? 2000 : pause);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }
}

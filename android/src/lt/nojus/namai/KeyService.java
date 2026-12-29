package lt.nojus.namai;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/**
 * Sees the remote's buttons in every app and keeps the one picked for the camera, and tells Home Assistant
 * which app is open. It cannot read what is on the screen.
 */
public class KeyService extends AccessibilityService {
    interface Learner {
        void onKey(KeyEvent event);
    }

    static volatile boolean running;
    /** Gets the next button while one is being picked. */
    static volatile Learner learner;

    /** The app on the screen, "" while it is off, null if not known yet. */
    static volatile String app;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private String last;

    private final BroadcastReceiver onScreen = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) tell("");
            else if (last != null) tell(last);
        }
    };

    private final Runnable send = new Runnable() {
        @Override
        public void run() {
            final String now = app;
            if (now == null || !Api.paired(KeyService.this)) return;
            new Thread() {
                @Override
                public void run() {
                    // An older one that waited is out of date by now.
                    if (!now.equals(app)) return;
                    try {
                        new Api(KeyService.this).post("foreground", new JSONObject().put("app", now));
                    } catch (IOException | JSONException ignored) {
                        // The message request tells it again within half a minute.
                    }
                }
            }.start();
        }
    };

    /** Some buttons have no code of their own, only a number from the remote. */
    static String name(KeyEvent e) {
        return e.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN ? "scan" + e.getScanCode() : "key" + e.getKeyCode();
    }

    @Override
    protected void onServiceConnected() {
        running = true;
        IntentFilter screen = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        screen.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(onScreen, screen);
    }

    @Override
    protected boolean onKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        Learner now = learner;
        if (now != null) {
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) now.onKey(e);
            return true;
        }
        if (!name(e).equals(Api.prefs(this).getString("pip_key", null)) || NoticeService.pip(this) == null) return false;
        if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) NoticeService.togglePip(this);
        return true;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        if (e.getPackageName() == null || e.getClassName() == null) return;
        String id = e.getPackageName().toString();
        // Google's screensaver covers the app without closing it.
        if (id.equals("com.google.android.apps.tv.dreamx") || id.equals(last)) return;
        try {
            // Messages, menus and the keyboard change windows too, but only an app has a page of that name.
            getPackageManager().getActivityInfo(new ComponentName(id, e.getClassName().toString()), 0);
        } catch (PackageManager.NameNotFoundException notAPage) {
            return;
        }
        last = id;
        if (((PowerManager) getSystemService(POWER_SERVICE)).isInteractive()) tell(id);
    }

    private void tell(String id) {
        app = id;
        ui.removeCallbacks(send);
        ui.postDelayed(send, 300);
    }

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        running = false;
        app = null;
        ui.removeCallbacks(send);
        try {
            unregisterReceiver(onScreen);
        } catch (IllegalArgumentException ignored) {
            // It was never connected.
        }
        super.onDestroy();
    }
}

package lt.nojus.namai;

import android.accessibilityservice.AccessibilityService;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/** Sees the remote's buttons in every app and keeps the one picked for the camera. Reads nothing else. */
public class KeyService extends AccessibilityService {
    interface Learner {
        void onKey(KeyEvent event);
    }

    static volatile boolean running;
    /** Gets the next button while one is being picked. */
    static volatile Learner learner;

    /** Some buttons have no code of their own, only a number from the remote. */
    static String name(KeyEvent e) {
        return e.getKeyCode() == KeyEvent.KEYCODE_UNKNOWN ? "scan" + e.getScanCode() : "key" + e.getKeyCode();
    }

    @Override
    protected void onServiceConnected() {
        running = true;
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
    public void onAccessibilityEvent(AccessibilityEvent event) {}

    @Override
    public void onInterrupt() {}

    @Override
    public void onDestroy() {
        running = false;
        super.onDestroy();
    }
}

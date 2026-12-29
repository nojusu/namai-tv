package lt.nojus.namai;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** Waits for the button that will show the camera. Opened from Home Assistant. */
public class ButtonActivity extends Activity implements KeyService.Learner {
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView title;
    private TextView hint;
    private final Runnable nothing = new Runnable() {
        @Override
        public void run() {
            hint.setText(R.string.button_nothing);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackground(Ui.background(this));
        root.addView(Ui.icon(this, "remote-tv", "television", Ui.accent), Ui.dp(this, 64), Ui.dp(this, 64));
        title = Ui.text(this, 30, Ui.TEXT, false);
        title.setPadding(0, Ui.dp(this, 26), 0, Ui.dp(this, 16));
        root.addView(title);
        hint = Ui.text(this, 16, Ui.MUTED, false);
        hint.setSingleLine(false);
        hint.setLines(3);
        hint.setLineSpacing(0, 1.2f);
        hint.setGravity(Gravity.CENTER_HORIZONTAL);
        root.addView(hint, Ui.dp(this, 520), -2);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!KeyService.running) {
            title.setText(R.string.button_off);
            hint.setText(R.string.button_off_hint);
            return;
        }
        JSONObject pip = NoticeService.pip(this);
        title.setText(R.string.button_press);
        hint.setText(getString(R.string.button_hint, pip == null ? "" : pip.optString("name")));
        KeyService.learner = this;
        ui.postDelayed(nothing, 12000);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (KeyService.learner == this) KeyService.learner = null;
        ui.removeCallbacks(nothing);
    }

    @Override
    public void onKey(final KeyEvent e) {
        final KeyEvent event = new KeyEvent(e);
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (KeyService.learner != ButtonActivity.this) return;
                ui.removeCallbacks(nothing);
                switch (event.getKeyCode()) {
                    case KeyEvent.KEYCODE_DPAD_UP:
                    case KeyEvent.KEYCODE_DPAD_DOWN:
                    case KeyEvent.KEYCODE_DPAD_LEFT:
                    case KeyEvent.KEYCODE_DPAD_RIGHT:
                    case KeyEvent.KEYCODE_DPAD_CENTER:
                    case KeyEvent.KEYCODE_ENTER:
                    case KeyEvent.KEYCODE_POWER:
                        // The TV could not be used without them.
                        hint.setText(R.string.button_refused);
                        return;
                    default:
                }
                KeyService.learner = null;
                Api.prefs(ButtonActivity.this).edit().putString("pip_key", KeyService.name(event)).apply();
                title.setText(R.string.button_saved);
                hint.setText(R.string.button_saved_hint);
            }
        });
    }
}

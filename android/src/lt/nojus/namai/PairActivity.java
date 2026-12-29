package lt.nojus.namai;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.security.SecureRandom;
import java.util.Locale;

/** Shows a code to type in Home Assistant. */
public class PairActivity extends Activity {
    private EditText address;
    private TextView status;
    private Thread loop;
    private String code;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        code = String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1000000));
        String url = getIntent().getStringExtra("url");
        // Another app must not be able to move a paired TV to its own server.
        if (url != null && !Api.paired(this)) save(url);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackground(Ui.background(this));

        TextView hint = Ui.text(this, 17, Ui.MUTED, false);
        hint.setSingleLine(false);
        hint.setGravity(Gravity.CENTER);
        hint.setText(R.string.pair_hint);
        root.addView(hint, Ui.dp(this, 460), -2);

        TextView big = Ui.text(this, 72, Ui.accent, false);
        big.setLetterSpacing(.12f);
        big.setText(code.substring(0, 3) + " " + code.substring(3));
        big.setPadding(0, Ui.dp(this, 26), 0, Ui.dp(this, 26));
        big.setGravity(Gravity.CENTER);
        root.addView(big);

        status = Ui.text(this, 14, Ui.MUTED, false);
        status.setSingleLine(false);
        status.setGravity(Gravity.CENTER);
        root.addView(status, Ui.dp(this, 460), Ui.dp(this, 44));

        TextView title = Ui.text(this, 13, Ui.MUTED, true);
        title.setText(R.string.address);
        title.setPadding(0, Ui.dp(this, 18), 0, Ui.dp(this, 8));
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        address = new EditText(this);
        address.setText(Api.base(this));
        address.setTextColor(Ui.TEXT);
        address.setTextSize(17);
        address.setSingleLine(true);
        address.setGravity(Gravity.CENTER);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setImeOptions(EditorInfo.IME_ACTION_DONE);
        address.setBackground(Ui.round(Ui.CARD, Ui.dp(this, 20)));
        address.setPadding(Ui.dp(this, 20), Ui.dp(this, 12), Ui.dp(this, 20), Ui.dp(this, 12));
        address.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int action, KeyEvent event) {
                save(v.getText().toString());
                restart();
                return false;
            }
        });
        root.addView(address, Ui.dp(this, 460), -2);
        setContentView(root);
    }

    private void save(String url) {
        url = url.trim().replaceAll("/+$", "");
        if (!url.matches("(?i)https?://.*")) url = "http://" + url;
        Api.prefs(this).edit().putString("base", url).putBoolean("paired", false).commit();
    }

    @Override
    protected void onStart() {
        super.onStart();
        restart();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (loop != null) loop.interrupt();
    }

    private void restart() {
        if (loop != null) loop.interrupt();
        if (!Api.prefs(this).contains("base")) save(Api.base(this));
        status.setText(R.string.pair_wait);
        final Api api = new Api(this);
        final JSONObject body = new JSONObject();
        try {
            String name = Settings.Global.getString(getContentResolver(), "device_name");
            body.put("id", Api.key(this, "id", 16));
            body.put("secret", Api.key(this, "secret", 32));
            body.put("code", code);
            body.put("name", name == null || name.isEmpty() ? Build.MODEL : name);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        loop = new Thread() {
            @Override
            public void run() {
                while (!isInterrupted()) {
                    boolean reached = false;
                    boolean done = false;
                    try {
                        Api.Reply r = api.post("pair", body);
                        reached = r.code == 200;
                        done = reached && new JSONObject(r.text()).optBoolean("paired");
                    } catch (IOException | JSONException ignored) {
                        // Shown as not reached.
                    }
                    if (isInterrupted()) return;
                    final boolean ok = reached;
                    final boolean paired = done;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (paired) finished();
                            else status.setText(ok ? R.string.pair_wait : R.string.pair_none);
                        }
                    });
                    if (paired) return;
                    try {
                        Thread.sleep(3000);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        };
        loop.start();
    }

    private void finished() {
        Api.prefs(this).edit().putBoolean("paired", true).remove("apps_sent").commit();
        startActivity(new Intent(this, HomeActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP));
        finish();
    }
}

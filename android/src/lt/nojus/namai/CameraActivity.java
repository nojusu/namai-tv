package lt.nojus.namai;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

import java.io.IOException;

/** One camera, full screen, about one picture a second. Left and right change the camera. */
public class CameraActivity extends Activity {
    private String[] ids;
    private String[] names;
    private volatile int index;
    private ImageView image;
    private TextView label;
    private Thread loop;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ids = getIntent().getStringArrayExtra("ids");
        names = getIntent().getStringArrayExtra("names");
        index = getIntent().getIntExtra("index", 0);
        if (ids == null || names == null || index >= ids.length) {
            finish();
            return;
        }
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        image = new ImageView(this);
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));
        label = Ui.text(this, 15, Ui.TEXT, true);
        label.setBackground(Ui.round(0xB31D1F29, Ui.dp(this, 20)));
        label.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
        p.setMargins(Ui.dp(this, 40), 0, 0, Ui.dp(this, 32));
        root.addView(label, p);
        setContentView(root);
        label.setText(names[index]);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ids == null) return;
        final Api api = new Api(this);
        loop = new Thread() {
            @Override
            public void run() {
                while (!isInterrupted()) {
                    final int at = index;
                    try {
                        Api.Reply r = api.get("camera/" + Uri.encode(ids[at]) + "?width=1280", 12000, false);
                        final Bitmap b = r.code == 200 ? BitmapFactory.decodeByteArray(r.body, 0, r.body.length) : null;
                        if (b != null) {
                            runOnUiThread(new Runnable() {
                                @Override
                                public void run() {
                                    if (at == index) image.setImageBitmap(b);
                                }
                            });
                        }
                        Thread.sleep(b == null ? 2000 : 700);
                    } catch (IOException e) {
                        try {
                            Thread.sleep(2000);
                        } catch (InterruptedException stop) {
                            return;
                        }
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        };
        loop.start();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (loop != null) loop.interrupt();
        finish();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent event) {
        int step = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0;
        if (step != 0 && ids.length > 1) {
            index = (index + step + ids.length) % ids.length;
            image.setImageDrawable(null);
            label.setText(names[index]);
            return true;
        }
        return super.onKeyDown(code, event);
    }
}

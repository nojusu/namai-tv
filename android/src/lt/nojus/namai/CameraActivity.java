package lt.nojus.namai;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * One camera, full screen: pictures at once, and live video in full quality as soon as it plays.
 * Left and right change the camera, OK turns its sound on.
 */
public class CameraActivity extends Activity {
    private static final long RETRY_MS = 8000;

    private String[] ids;
    private String[] names;
    private volatile int index;
    /** Grows with every camera and retry, so late answers of the previous one are ignored. */
    private volatile int turn;
    private volatile boolean playing;
    private boolean sound;
    private Api api;
    private FrameLayout root;
    private ImageView image;
    private LinearLayout label;
    private TextView name;
    private TextView state;
    private WebView video;
    private Thread loop;

    private final Runnable hideLabel = new Runnable() {
        @Override
        public void run() {
            label.animate().alpha(0f).setDuration(200).start();
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ids = getIntent().getStringArrayExtra("ids");
        names = getIntent().getStringArrayExtra("names");
        index = getIntent().getIntExtra("index", 0);
        if (ids == null || names == null || index >= ids.length) {
            ids = null;
            finish();
            return;
        }
        api = new Api(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        image = new ImageView(this);
        root.addView(image, new FrameLayout.LayoutParams(-1, -1));

        label = new LinearLayout(this);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setBackground(Ui.round(0xB31D1F29, Ui.dp(this, 20)));
        label.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        name = Ui.text(this, 15, Ui.TEXT, true);
        label.addView(name);
        state = Ui.text(this, 13, Ui.MUTED, false);
        state.setPadding(Ui.dp(this, 12), 0, 0, 0);
        label.addView(state);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
        p.setMargins(Ui.dp(this, 40), 0, 0, Ui.dp(this, 32));
        root.addView(label, p);
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ids == null) return;
        loop = new Pictures();
        loop.start();
        open();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (loop != null) loop.interrupt();
        finish();
    }

    @Override
    protected void onDestroy() {
        if (video != null) video.destroy();
        super.onDestroy();
        // This process is only for the web view, and gives its memory back.
        android.os.Process.killProcess(android.os.Process.myPid());
    }

    private void tell(int text) {
        name.setText(names[index]);
        state.setText(text);
        label.removeCallbacks(hideLabel);
        label.animate().cancel();
        label.setAlpha(1f);
    }

    /** Asks Home Assistant for the camera's video and plays it over the pictures. */
    private void open() {
        final int mine = ++turn;
        final String id = ids[index];
        playing = false;
        tell(R.string.video_loading);
        if (video != null) {
            root.removeView(video);
            video.destroy();
            video = null;
        }
        new Thread() {
            @Override
            public void run() {
                String found = null;
                String made = null;
                try {
                    Api.Reply r = api.get("stream/" + Uri.encode(id), 35000, false);
                    if (r.code == 200) found = new JSONObject(r.text()).getString("url");
                    if (found != null) made = asset("camera.html").replace("/*HLS*/", asset("hls.js"));
                } catch (IOException | JSONException e) {
                    Log.w("NamaiTV", "No video", e);
                }
                final String url = found;
                final String page = made;
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        if (mine != turn || isDestroyed()) return;
                        if (page == null) failed(mine);
                        else play(mine, page, url);
                    }
                });
            }
        }.start();
    }

    private void play(final int mine, String page, final String url) {
        video = new WebView(this);
        video.setBackgroundColor(0xFF000000);
        // Seen only once it plays. Fully clear views are not drawn, and then nothing would play.
        video.setAlpha(.01f);
        video.setFocusable(false);
        WebSettings s = video.getSettings();
        s.setJavaScriptEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        video.addJavascriptInterface(new Page(), "TV");
        video.setWebViewClient(new WebViewClient() {
            private boolean started;

            @Override
            public void onPageFinished(WebView v, String address) {
                if (started) return;
                started = true;
                v.evaluateJavascript("start(" + mine + "," + JSONObject.quote(url) + ")", null);
            }
        });
        root.addView(video, 1, new FrameLayout.LayoutParams(-1, -1));
        // From Home Assistant's own address, so the page may load the video.
        video.loadDataWithBaseURL(Api.base(this) + "/", page, "text/html", "utf-8", null);
    }

    /** What the page tells back. */
    private final class Page {
        @JavascriptInterface
        public void playing(final int id, final String size) {
            Log.i("NamaiTV", "Video " + size);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (id != turn || video == null) return;
                    playing = true;
                    video.animate().alpha(1f).setDuration(200).start();
                    if (sound) video.evaluateJavascript("sound(true)", null);
                    tell(sound ? R.string.video_sound_on : R.string.video_sound_off);
                    label.postDelayed(hideLabel, 4000);
                }
            });
        }

        @JavascriptInterface
        public void failed(final int id, String why) {
            Log.w("NamaiTV", "Video stopped: " + why);
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    CameraActivity.this.failed(id);
                }
            });
        }
    }

    /** The pictures go on, and the video is tried again. */
    private void failed(final int mine) {
        if (mine != turn) return;
        playing = false;
        if (video != null) video.setAlpha(.01f);
        tell(R.string.video_none);
        root.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (mine == turn && !isDestroyed()) open();
            }
        }, RETRY_MS);
    }

    private String asset(String file) throws IOException {
        try (InputStream in = getAssets().open(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }

    /** Several pictures a second until the video plays. */
    private final class Pictures extends Thread {
        @Override
        public void run() {
            try {
                while (!isInterrupted()) {
                    if (playing) {
                        Thread.sleep(300);
                        continue;
                    }
                    final int at = index;
                    Bitmap b = null;
                    try {
                        Api.Reply r = api.get("camera/" + Uri.encode(ids[at]) + "?width=1280", 12000, false);
                        if (r.code == 200) b = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                    } catch (IOException ignored) {
                        // The previous picture stays.
                    }
                    final Bitmap picture = b;
                    if (picture != null) {
                        runOnUiThread(new Runnable() {
                            @Override
                            public void run() {
                                if (at == index) image.setImageBitmap(picture);
                            }
                        });
                    }
                    Thread.sleep(picture == null ? 2000 : 250);
                }
            } catch (InterruptedException stop) {
                // The camera was closed.
            }
        }
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent event) {
        int step = code == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 0;
        if (step != 0 && ids.length > 1) {
            index = (index + step + ids.length) % ids.length;
            image.setImageDrawable(null);
            open();
            return true;
        }
        if ((code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) && event.getRepeatCount() == 0
                && playing && video != null) {
            sound = !sound;
            video.evaluateJavascript("sound(" + sound + ")", null);
            tell(sound ? R.string.video_sound_on : R.string.video_sound_off);
            label.postDelayed(hideLabel, 3000);
            return true;
        }
        return super.onKeyDown(code, event);
    }
}

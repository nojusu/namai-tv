package lt.nojus.namai;

import android.app.Activity;
import android.os.AsyncTask;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** The owner's dashboard. Runs in its own process, which ends with it and gives its memory back. */
public class WebActivity extends Activity {
    private WebView web;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        final String base = Api.base(this);
        web = new WebView(this);
        web.setBackgroundColor(Ui.BG);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.setWebViewClient(new WebViewClient() {
            // Overrides an API 24 method, so @Override would not compile against API 23.
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                // Only Home Assistant opens here.
                return !(request.getUrl() + "/").startsWith(base + "/");
            }
        });
        setContentView(web);
        String path = getIntent().getStringExtra("path");
        signIn(base, path == null ? "/" : path.startsWith("/") ? path : "/" + path);
        web.requestFocus();
    }

    /** Leaves the sign-in where Home Assistant's own login page would, then opens the dashboard. */
    private void signIn(final String base, final String path) {
        final Api api = new Api(this);
        new AsyncTask<Void, Void, String>() {
            @Override
            protected String doInBackground(Void... none) {
                try {
                    Api.Reply r = api.post("session", new JSONObject());
                    return r.code == 200 ? new JSONObject(r.text()).toString() : null;
                } catch (IOException | JSONException e) {
                    return null;
                }
            }

            @Override
            protected void onPostExecute(String tokens) {
                if (isDestroyed()) return;
                if (tokens == null) {
                    // No user picked in the options: Home Assistant asks for one.
                    web.loadUrl(base + path);
                    return;
                }
                String script = "localStorage.setItem('hassTokens'," + quote(tokens) + ");"
                        + "localStorage.setItem('dockedSidebar','\"always_hidden\"');"
                        + "location.replace(" + quote(base + path) + ");";
                web.loadDataWithBaseURL(base + "/", "<body style='background:#11131c'><script>" + script + "</script>",
                        "text/html", "utf-8", null);
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);
    }

    /** A JavaScript string that cannot end the script element. */
    private static String quote(String s) {
        return JSONObject.quote(s).replace("<", "\\u003c");
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onStop() {
        super.onStop();
        finish();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
        android.os.Process.killProcess(android.os.Process.myPid());
    }
}

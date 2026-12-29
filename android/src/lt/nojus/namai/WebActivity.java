package lt.nojus.namai;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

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
        web.loadUrl(base + (path == null ? "/" : path.startsWith("/") ? path : "/" + path));
        web.requestFocus();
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

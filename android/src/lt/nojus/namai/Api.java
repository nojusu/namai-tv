package lt.nojus.namai;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/** Talks to the Namai TV integration with this TV's own key. */
final class Api {
    static final class Reply {
        final int code;
        final byte[] body;

        Reply(int code, byte[] body) {
            this.code = code;
            this.body = body;
        }

        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private static final int MAX_BODY = 8 * 1024 * 1024;
    private final SharedPreferences prefs;
    private volatile HttpURLConnection live;

    Api(Context c) {
        prefs = prefs(c);
    }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("namai", Context.MODE_PRIVATE);
    }

    static boolean paired(Context c) {
        return prefs(c).getBoolean("paired", false);
    }

    static String base(Context c) {
        return prefs(c).getString("base", "http://homeassistant.local:8123");
    }

    /** A random value made once and kept. */
    static synchronized String key(Context c, String name, int bytes) {
        String value = prefs(c).getString(name, null);
        if (value == null) {
            byte[] raw = new byte[bytes];
            new SecureRandom().nextBytes(raw);
            StringBuilder hex = new StringBuilder();
            for (byte b : raw) hex.append(String.format("%02x", b & 0xff));
            value = hex.toString();
            prefs(c).edit().putString(name, value).commit();
        }
        return value;
    }

    Reply get(String path, int readTimeoutMs, boolean cancellable) throws IOException {
        return request("GET", path, null, readTimeoutMs, cancellable);
    }

    Reply post(String path, JSONObject body) throws IOException {
        return request("POST", path, body.toString().getBytes(StandardCharsets.UTF_8), 15000, false);
    }

    /** Ends the waiting request, so nothing runs while another app is open. */
    void cancel() {
        HttpURLConnection c = live;
        if (c != null) c.disconnect();
    }

    private Reply request(String method, String path, byte[] body, int readTimeoutMs, boolean cancellable)
            throws IOException {
        HttpURLConnection c =
                (HttpURLConnection) new URL(prefs.getString("base", "") + "/api/namai_tv/" + path).openConnection();
        if (cancellable) live = c;
        try {
            c.setRequestMethod(method);
            c.setConnectTimeout(5000);
            c.setReadTimeout(readTimeoutMs);
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            if (prefs.getBoolean("paired", false)) {
                c.setRequestProperty("Authorization", "NamaiTV " + prefs.getString("secret", ""));
            }
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body);
                }
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            return new Reply(code, in == null ? new byte[0] : read(in));
        } finally {
            if (cancellable) live = null;
            c.disconnect();
        }
    }

    private static byte[] read(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
                if (out.size() > MAX_BODY) throw new IOException("too large");
            }
            return out.toByteArray();
        } finally {
            in.close();
        }
    }
}

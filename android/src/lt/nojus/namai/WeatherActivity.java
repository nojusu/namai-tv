package lt.nojus.namai;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Today in detail, the next 24 hours and the coming days. */
public class WeatherActivity extends Activity {
    private static final int GLASS = 0x8011131C;
    private static final long REFRESH_MS = 10 * 60000;

    private SkyView sky;
    private LinearLayout page;
    private TextView status;
    private Thread loop;

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.setBackground(Ui.background(this));
        sky = new SkyView(this);
        root.addView(sky, new FrameLayout.LayoutParams(-1, -1));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(48), dp(28), dp(48), dp(26));
        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        status = Ui.text(this, 16, Ui.TEXT, false);
        status.setVisibility(View.GONE);
        root.addView(status, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        final Api api = new Api(this);
        loop = new Thread() {
            @Override
            public void run() {
                boolean shown = false;
                while (!isInterrupted()) {
                    JSONObject found = null;
                    int code = 0;
                    try {
                        Api.Reply r = api.get("weather", 25000, false);
                        code = r.code;
                        if (code == 200) found = new JSONObject(r.text());
                    } catch (IOException | JSONException ignored) {
                        // Shown below.
                    }
                    if (isInterrupted()) return;
                    final JSONObject weather = found;
                    final boolean first = !shown;
                    shown |= weather != null;
                    runOnUiThread(new Runnable() {
                        @Override
                        public void run() {
                            if (isDestroyed()) return;
                            if (weather != null) show(weather);
                            else if (first) {
                                status.setText(R.string.offline);
                                status.setVisibility(View.VISIBLE);
                            }
                        }
                    });
                    try {
                        Thread.sleep(weather == null ? 5000 : REFRESH_MS);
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
        loop.interrupt();
        finish();
    }

    private static String text(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : o.optString(key);
    }

    private static String time(String format, long at) {
        return new SimpleDateFormat(format, Locale.getDefault()).format(new Date(at));
    }

    private TextView label(float size, int color, boolean medium, String text) {
        TextView t = Ui.text(this, size, color, medium);
        t.setText(text);
        return t;
    }

    private void show(JSONObject w) {
        status.setVisibility(View.GONE);
        sky.show(w.optString("phase", "night"), w);
        boolean first = page.getChildCount() == 0;
        page.removeAllViews();
        JSONArray hours = w.optJSONArray("hourly");
        JSONArray days = w.optJSONArray("daily");
        View[] parts = {
                now(w, days == null ? null : days.optJSONObject(0)),
                hours == null || hours.length() == 0 ? null : hours(hours),
                days == null || days.length() == 0 ? null : days(days)};
        int[] heights = {dp(168), dp(132), 0};
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] == null) continue;
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, heights[i], heights[i] == 0 ? 1f : 0f);
            if (page.getChildCount() > 0) p.topMargin = dp(14);
            page.addView(parts[i], p);
            if (first) Ui.rise(parts[i], i * 3);
        }
    }

    private View now(JSONObject w, JSONObject today) {
        LinearLayout line = new LinearLayout(this);
        line.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        String outdoor = text(w, "outdoor");
        TextView where = label(14, 0xFFFFFFFF, true, getString(outdoor.isEmpty() ? R.string.weather_now : R.string.outdoor));
        left.addView(where);
        LinearLayout big = new LinearLayout(this);
        big.setGravity(Gravity.CENTER_VERTICAL);
        TextView degrees = label(76, 0xFFFFFFFF, false, text(w, "temperature"));
        degrees.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        big.addView(degrees);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(58), dp(58));
        ip.leftMargin = dp(18);
        big.addView(Ui.icon(this, HomeActivity.weatherIcon(w.optString("condition")), "weather-cloudy", 0xFFFFFFFF), ip);
        left.addView(big);
        StringBuilder under = new StringBuilder(text(w, "text"));
        if (today != null) {
            under.append("   ↑ ").append(text(today, "temperature"));
            if (!text(today, "low").isEmpty()) under.append("   ↓ ").append(text(today, "low"));
        }
        TextView more = label(16, 0xFFFFFFFF, true, under.toString());
        left.addView(more);
        for (TextView t : new TextView[] {where, degrees, more}) t.setShadowLayer(dp(5), 0, dp(1), 0xA0000000);
        line.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        // Whatever the weather service knows, at most eight.
        String[][] facts = {
                {"thermometer", getString(R.string.feels), text(w, "feels")},
                {"cloud-outline", getString(R.string.forecast_says), outdoor.isEmpty() ? "" : text(w, "forecast")},
                {"umbrella-outline", getString(R.string.rain), rain(today)},
                {"navigation", getString(R.string.wind), text(w, "wind_speed")},
                {"weather-windy", getString(R.string.gusts), text(w, "gust")},
                {"water-percent", getString(R.string.humidity), text(w, "humidity")},
                {"gauge", getString(R.string.pressure), text(w, "pressure")},
                {"weather-sunny", getString(R.string.uv), text(w, "uv")},
                {"weather-sunset-up", getString(R.string.sunrise), w.isNull("sunrise") ? "" : time("H:mm", w.optLong("sunrise"))},
                {"weather-sunset-down", getString(R.string.sunset), w.isNull("sunset") ? "" : time("H:mm", w.optLong("sunset"))},
                {"weather-cloudy", getString(R.string.clouds), text(w, "clouds")}};
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        int n = 0;
        for (String[] f : facts) {
            if (f[2].isEmpty() || n == 9) continue;
            if (n++ % 3 == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, 0, 1f);
                if (n > 1) rp.topMargin = dp(8);
                grid.addView(row, rp);
            }
            LinearLayout fact = new LinearLayout(this);
            fact.setGravity(Gravity.CENTER_VERTICAL);
            fact.setPadding(dp(13), 0, dp(10), 0);
            fact.setBackground(Ui.round(GLASS, dp(16)));
            ImageView icon = Ui.icon(this, f[0], "thermometer", Ui.accent);
            // The arrow points where the wind blows to.
            if (f[0].equals("navigation") && !w.isNull("bearing")) icon.setRotation((float) w.optDouble("bearing") + 180);
            fact.addView(icon, dp(21), dp(21));
            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(11), 0, 0, 0);
            words.addView(label(11, Ui.MUTED, false, f[1]));
            TextView value = label(15, Ui.TEXT, true, f[2]);
            value.setPadding(0, dp(3), 0, 0);
            words.addView(value);
            fact.addView(words);
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(dp(148), -1);
            if (n % 3 != 1) fp.leftMargin = dp(8);
            row.addView(fact, fp);
        }
        line.addView(grid, new LinearLayout.LayoutParams(-2, -1));
        return line;
    }

    /** Amount and chance, whichever are known. */
    private static String rain(JSONObject part) {
        String amount = text(part, "rain");
        String chance = part == null || part.isNull("chance") || part.optInt("chance") == 0 ? "" : part.optInt("chance") + " %";
        return amount.isEmpty() ? chance : chance.isEmpty() ? amount : amount + " · " + chance;
    }

    private View hours(JSONArray hours) {
        final HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackground(Ui.round(GLASS, dp(22)));
        Ui.clip(scroll, dp(22));
        // Left and right on the remote move it.
        scroll.setFocusable(true);
        LinearLayout line = new LinearLayout(this);
        line.setPadding(dp(8), dp(12), dp(8), dp(12));
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.optJSONObject(i);
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER_HORIZONTAL);
            boolean midnight = time("H", h.optLong("at")).equals("0");
            one.addView(label(12, i == 0 || midnight ? Ui.accent : Ui.MUTED, true,
                    i == 0 ? getString(R.string.now) : time(midnight ? "EEE" : "H:mm", h.optLong("at"))));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(27), dp(27));
            ip.topMargin = dp(9);
            ip.bottomMargin = dp(8);
            one.addView(Ui.icon(this, HomeActivity.weatherIcon(h.optString("condition")), "weather-cloudy", Ui.TEXT), ip);
            one.addView(label(16, Ui.TEXT, true, text(h, "temperature")));
            TextView wet = label(11, Ui.accent, false, text(h, "rain").isEmpty() ? rain(h) : text(h, "rain"));
            wet.setPadding(0, dp(7), 0, 0);
            one.addView(wet);
            line.addView(one, dp(64), -1);
        }
        scroll.addView(line);
        scroll.post(new Runnable() {
            @Override
            public void run() {
                scroll.requestFocus();
            }
        });
        return scroll;
    }

    private View days(JSONArray days) {
        LinearLayout line = new LinearLayout(this);
        for (int i = 0; i < days.length(); i++) {
            JSONObject d = days.optJSONObject(i);
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER);
            one.setBackground(Ui.round(GLASS, dp(20)));
            boolean today = time("yyyyDDD", d.optLong("at")).equals(time("yyyyDDD", System.currentTimeMillis()));
            String name = time("EEE", d.optLong("at"));
            one.addView(label(13, today ? Ui.accent : Ui.TEXT, true, today ? getString(R.string.today) : name));
            one.addView(gap(label(11, Ui.MUTED, false, time("MM-dd", d.optLong("at"))), 3));
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(34), dp(34));
            ip.topMargin = dp(8);
            ip.bottomMargin = dp(8);
            one.addView(Ui.icon(this, HomeActivity.weatherIcon(d.optString("condition")), "weather-cloudy", Ui.TEXT), ip);
            LinearLayout range = new LinearLayout(this);
            range.setGravity(Gravity.CENTER);
            range.addView(label(18, Ui.TEXT, true, text(d, "temperature")));
            TextView low = label(14, Ui.MUTED, false, text(d, "low"));
            low.setPadding(dp(7), 0, 0, 0);
            range.addView(low);
            one.addView(range);
            String wet = text(d, "rain").isEmpty() ? rain(d) : text(d, "rain");
            one.addView(gap(label(11, Ui.accent, false, wet.isEmpty() ? "–" : wet), 7));
            one.addView(gap(label(11, Ui.MUTED, false, text(d, "wind")), 4));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) p.leftMargin = dp(10);
            line.addView(one, p);
        }
        return line;
    }

    private TextView gap(TextView t, int top) {
        t.setPadding(0, dp(top), 0, 0);
        return t;
    }
}

package lt.nojus.namai;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** The weather now and ahead. Picking an hour or a day shows its details and its sky. */
public class WeatherActivity extends Activity {
    private static final int GLASS = 0x8011131C;
    private static final long REFRESH_MS = 10 * 60000;

    private SkyView sky;
    private LinearLayout page;
    private TextView status;
    private Thread loop;
    private final Handler ui = new Handler(Looper.getMainLooper());
    /** "now", "h" or "d" with the time of an hour or a day, in the order shown. */
    private final Map<String, View> tiles = new LinkedHashMap<>();
    private String selected = "now";
    private JSONObject now;
    private JSONArray days;
    private LinearLayout head;
    private Strip strip;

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
        page.setPadding(dp(48), dp(28), dp(48), dp(24));
        page.setClipChildren(false);
        page.setClipToPadding(false);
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
        ui.removeCallbacksAndMessages(null);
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
        boolean first = page.getChildCount() == 0;
        String before = selected;
        page.removeAllViews();
        tiles.clear();
        now = w;
        days = w.optJSONArray("daily");
        head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        page.addView(head, -1, dp(168));
        JSONArray hours = w.optJSONArray("hourly");
        View[] parts = {hours == null || hours.length() == 0 ? null : hours(hours),
                days == null || days.length() == 0 ? null : days(days)};
        for (int i = 0; i < 2; i++) {
            if (parts[i] == null) continue;
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, i == 0 ? dp(136) : 0, i);
            p.topMargin = dp(12);
            page.addView(parts[i], p);
            if (first) Ui.rise(parts[i], i * 3 + 3);
        }
        select("now", w);
        // A refresh leaves the remote where it was.
        View focus = tiles.containsKey(before) ? tiles.get(before) : tiles.isEmpty() ? null : tiles.values().iterator().next();
        if (focus != null) focus.requestFocus();
    }

    /** The top of the page and the sky follow the hour or day the remote is on. */
    private void select(String id, final JSONObject part) {
        selected = id;
        ui.removeCallbacksAndMessages(null);
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                sky.show(part.optString("phase", "night"), part);
            }
        }, sky.quick ? 220 : 0);
        sky.quick = true;
        head.removeAllViews();
        head(id, part);
        String day = date(id.equals("now") ? System.currentTimeMillis() : part.optLong("at"));
        for (Map.Entry<String, View> e : tiles.entrySet()) {
            if (e.getKey().startsWith("d")) {
                ((Tile) e.getValue()).setMarked(day.equals(date(Long.parseLong(e.getKey().substring(1)))));
            }
        }
    }

    private static String date(long at) {
        return time("yyyyDDD", at);
    }

    /** Names of days start with a capital here, though not in every language's calendar. */
    private static String capital(String s) {
        return s.isEmpty() ? s : s.substring(0, 1).toUpperCase(Locale.getDefault()) + s.substring(1);
    }

    private JSONObject dayOf(long at) {
        for (int i = 0; days != null && i < days.length(); i++) {
            if (time("yyyyDDD", days.optJSONObject(i).optLong("at")).equals(time("yyyyDDD", at))) return days.optJSONObject(i);
        }
        return null;
    }

    private void head(String id, JSONObject w) {
        boolean isNow = id.equals("now");
        boolean isDay = id.startsWith("d");
        long at = isNow ? System.currentTimeMillis() : w.optLong("at");
        JSONObject day = isDay ? w : dayOf(at);
        String outdoor = text(w, "outdoor");
        String name = isNow ? getString(outdoor.isEmpty() ? R.string.weather_now : R.string.outdoor)
                : capital(time(isDay ? getString(R.string.date_format) : "EEEE, H:mm", at));

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        TextView where = label(15, 0xFFFFFFFF, true, name);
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
        if (day != null && !text(day, "low").isEmpty()) {
            under.append("   ↑ ").append(text(day, "temperature")).append("   ↓ ").append(text(day, "low"));
        }
        TextView more = label(16, 0xFFFFFFFF, true, under.toString());
        left.addView(more);
        for (TextView t : new TextView[] {where, degrees, more}) t.setShadowLayer(dp(5), 0, dp(1), 0xA0000000);
        head.addView(left, new LinearLayout.LayoutParams(0, -2, 1f));

        // Whatever the weather service knows, at most nine.
        JSONObject sun = isNow ? w : day;
        String[][] facts = {
                {"thermometer", getString(R.string.feels), text(w, "feels")},
                {"cloud-outline", getString(R.string.forecast_says), outdoor.isEmpty() ? "" : text(w, "forecast")},
                {"umbrella-outline", getString(isNow ? R.string.rain : R.string.rain_then), rain(isNow ? day : w)},
                {"navigation", getString(R.string.wind), text(w, "wind_speed")},
                {"weather-windy", getString(R.string.gusts), text(w, "gust")},
                {"water-percent", getString(R.string.humidity), text(w, "humidity")},
                {"gauge", getString(R.string.pressure), text(w, "pressure")},
                {"weather-sunny", getString(R.string.uv), text(w, "uv")},
                {"weather-sunset-up", getString(R.string.sunrise), clock(sun, "sunrise")},
                {"weather-sunset-down", getString(R.string.sunset), clock(sun, "sunset")},
                {"weather-cloudy", getString(R.string.clouds), text(w, "clouds")}};
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = null;
        int n = 0;
        for (String[] f : facts) {
            if (f[2].isEmpty() || n == 9) continue;
            if (n++ % 3 == 0) {
                row = new LinearLayout(this);
                LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, dp(50));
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
        head.addView(grid, new LinearLayout.LayoutParams(dp(460), -2));
    }

    private static String clock(JSONObject o, String key) {
        return o == null || o.isNull(key) ? "" : time("H:mm", o.optLong(key));
    }

    /** Amount and chance, whichever are known. */
    private static String rain(JSONObject part) {
        String amount = text(part, "rain");
        String chance = part == null || part.isNull("chance") || part.optInt("chance") == 0 ? "" : part.optInt("chance") + " %";
        return amount.isEmpty() ? chance : chance.isEmpty() ? amount : amount + " · " + chance;
    }

    private static LinearLayout.LayoutParams middle(int width, int height, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, height);
        p.gravity = Gravity.CENTER_HORIZONTAL;
        p.topMargin = top;
        return p;
    }

    private Tile tile(final String id, final JSONObject part, int color, LinearLayout content) {
        Tile tile = new Tile(this, 18) {
            @Override
            protected void onFocusChanged(boolean focused, int direction, android.graphics.Rect previous) {
                super.onFocusChanged(focused, direction, previous);
                if (focused && !id.equals(selected)) select(id, part);
                if (focused && id.startsWith("d")) toHour(part.optLong("at"), false);
            }
        };
        tile.setGlass(color);
        tile.addView(content, new FrameLayout.LayoutParams(-1, -1));
        tile.setContentDescription(text(part, "text") + " " + text(part, "temperature"));
        tiles.put(id, tile);
        return tile;
    }

    /** Moves the hours to a day, and the remote too if asked. False if that day has no hours. */
    private boolean toHour(long day, boolean focus) {
        String wanted = time("yyyyDDD", day);
        for (String id : tiles.keySet()) {
            boolean match = id.equals("now") ? wanted.equals(time("yyyyDDD", System.currentTimeMillis()))
                    : id.startsWith("h") && wanted.equals(time("yyyyDDD", Long.parseLong(id.substring(1))));
            if (!match) continue;
            View hour = tiles.get(id);
            strip.smoothScrollTo(hour.getLeft() - dp(12), 0);
            if (focus) hour.requestFocus();
            return true;
        }
        return false;
    }

    private View hours(JSONArray hours) {
        strip = new Strip(this, dp(76));
        strip.setBackground(Ui.round(GLASS, dp(22)));
        Ui.clip(strip, dp(22));
        LinearLayout line = new LinearLayout(this);
        line.setPadding(dp(10), dp(8), dp(10), dp(8));
        // The tile the remote is on grows a little over the others.
        line.setClipToPadding(false);
        line.setClipChildren(false);
        for (int i = 0; i < hours.length(); i++) {
            JSONObject h = hours.optJSONObject(i);
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER);
            boolean midnight = time("H", h.optLong("at")).equals("0");
            one.addView(label(12, i == 0 || midnight ? Ui.accent : Ui.MUTED, true,
                    i == 0 ? getString(R.string.now) : capital(time(midnight ? "EEEE" : "H:mm", h.optLong("at")))), middle(-2, -2, 0));
            one.addView(Ui.icon(this, HomeActivity.weatherIcon(h.optString("condition")), "weather-cloudy", Ui.TEXT),
                    middle(dp(27), dp(27), dp(9)));
            one.addView(label(16, Ui.TEXT, true, text(i == 0 ? now : h, "temperature")), middle(-2, -2, dp(8)));
            String wet = text(h, "rain").isEmpty() ? rain(h) : text(h, "rain");
            one.addView(label(11, Ui.accent, false, wet), middle(-2, -2, dp(7)));
            line.addView(i == 0 ? tile("now", now, 0, one) : tile("h" + h.optLong("at"), h, 0, one), dp(midnight && i > 0 ? 104 : 66), -1);
        }
        strip.addView(line);
        return strip;
    }

    private View days(JSONArray days) {
        LinearLayout line = new LinearLayout(this);
        line.setClipChildren(false);
        for (int i = 0; i < days.length(); i++) {
            final JSONObject d = days.optJSONObject(i);
            LinearLayout one = new LinearLayout(this);
            one.setOrientation(LinearLayout.VERTICAL);
            one.setGravity(Gravity.CENTER);
            boolean today = time("yyyyDDD", d.optLong("at")).equals(time("yyyyDDD", System.currentTimeMillis()));
            one.addView(label(13, today ? Ui.accent : Ui.TEXT, true,
                    today ? getString(R.string.today) : capital(time("EEEE", d.optLong("at")))), middle(-2, -2, 0));
            one.addView(label(11, Ui.MUTED, false, time("MM-dd", d.optLong("at"))), middle(-2, -2, dp(3)));
            one.addView(Ui.icon(this, HomeActivity.weatherIcon(d.optString("condition")), "weather-cloudy", Ui.TEXT),
                    middle(dp(34), dp(34), dp(7)));
            LinearLayout range = new LinearLayout(this);
            range.setGravity(Gravity.CENTER);
            range.addView(label(18, Ui.TEXT, true, text(d, "temperature")));
            TextView low = label(14, Ui.MUTED, false, text(d, "low"));
            low.setPadding(dp(7), 0, 0, 0);
            range.addView(low);
            one.addView(range, middle(-2, -2, dp(7)));
            String wet = text(d, "rain").isEmpty() ? rain(d) : text(d, "rain");
            one.addView(label(11, Ui.accent, false, wet.isEmpty() ? "–" : wet), middle(-2, -2, dp(7)));
            one.addView(label(11, Ui.MUTED, false, text(d, "wind_speed")), middle(-2, -2, dp(4)));
            Tile tile = tile("d" + d.optLong("at"), d, GLASS, one);
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (!toHour(d.optLong("at"), true)) {
                        Toast.makeText(WeatherActivity.this, R.string.no_hours, Toast.LENGTH_SHORT).show();
                    }
                }
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1f);
            if (i > 0) p.leftMargin = dp(10);
            line.addView(tile, p);
        }
        return line;
    }
}

package lt.nojus.namai;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextClock;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The home screen: time, weather, home status, apps, scenes, lights and cameras. */
public class HomeActivity extends Activity {
    private static final long CAMERA_EVERY_MS = 10000;
    private static final long PHOTO_EVERY_MS = 10 * 60000;
    private static final String JELLYFIN = "org.jellyfin.androidtv";

    /** A titled row of tiles. It is rebuilt only when its list changes, so focus stays put. */
    private final class Row {
        final LinearLayout box;
        final LinearLayout tiles;
        final HorizontalScrollView scroll;
        final Map<String, View> byId = new HashMap<>();
        String signature = "";

        Row(int title, float height) {
            box = new LinearLayout(HomeActivity.this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setClipChildren(false);
            if (title != 0) {
                TextView t = Ui.text(HomeActivity.this, 13, Ui.MUTED, true);
                t.setText(title);
                t.setPadding(dp(48), dp(8), 0, 0);
                box.addView(t);
            }
            scroll = new HorizontalScrollView(HomeActivity.this);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setClipToPadding(false);
            scroll.setClipChildren(false);
            scroll.setFocusable(false);
            scroll.setPadding(dp(41), dp(11), dp(41), dp(13));
            tiles = new LinearLayout(HomeActivity.this);
            tiles.setClipChildren(false);
            tiles.setClipToPadding(false);
            scroll.addView(tiles);
            box.addView(scroll, -1, dp(height + 24));
        }

        void add(String id, View v, int width) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(width, -1);
            p.setMargins(dp(7), 0, dp(7), 0);
            tiles.addView(v, p);
            byId.put(id, v);
            Ui.rise(v, tiles.getChildCount());
        }

        /** True if the tiles have to be made again. */
        boolean reset(String wanted) {
            if (wanted.equals(signature)) return false;
            signature = wanted;
            tiles.removeAllViews();
            byId.clear();
            return true;
        }
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Map<String, Row> rows = new HashMap<>();
    private Api api;
    private FrameLayout root;
    private ScrollView scroll;
    private LinearLayout page;
    private LinearLayout chips;
    private LinearLayout weather;
    private TextView offline;
    private Live live;
    private Cameras cameras;
    private Photos photos;
    private ImageView photo;
    private volatile long photoAt;
    private final Map<String, Bitmap> posters = new HashMap<>();
    private volatile JSONObject data = new JSONObject();
    private String order = "";
    private Map<String, Apps.App> installed = new HashMap<>();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        api = new Api(this);
        Api.key(this, "id", 16);
        Api.key(this, "secret", 32);
        build();
    }

    private int dp(float v) {
        return Ui.dp(this, v);
    }

    private void build() {
        root = new FrameLayout(this);
        photo = new ImageView(this);
        photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
        photo.setAlpha(0f);
        // Darker where the text is.
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xA611131C, 0x7311131C, 0xD911131C});
        photo.setForeground(shade);
        root.addView(photo, new FrameLayout.LayoutParams(-1, -1));
        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFocusable(false);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setPadding(0, dp(30), 0, dp(30));
        scroll.addView(page);
        root.addView(scroll, new FrameLayout.LayoutParams(-1, -1));

        LinearLayout header = new LinearLayout(this);
        header.setPadding(dp(48), 0, dp(48), dp(14));
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout time = new LinearLayout(this);
        time.setOrientation(LinearLayout.VERTICAL);
        TextClock clock = clock("H:mm", "h:mm", 58, Ui.TEXT);
        clock.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        time.addView(clock);
        String date = getString(R.string.date_format);
        TextClock day = clock(date, date, 15, Ui.MUTED);
        day.setPadding(dp(3), dp(4), 0, 0);
        time.addView(day);
        header.addView(time);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.END);
        weather = new LinearLayout(this);
        weather.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setClipChildren(false);
        top.addView(weather, -2, dp(44));
        top.addView(corner("apps", R.string.all_apps, new Intent(this, AppsActivity.class)), cornerParams(22));
        top.addView(corner("cog-outline", R.string.settings, new Intent(Settings.ACTION_SETTINGS)), cornerParams(10));
        right.setClipChildren(false);
        header.setClipChildren(false);
        right.addView(top, -2, dp(44));
        chips = new LinearLayout(this);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, dp(34));
        cp.topMargin = dp(10);
        right.addView(chips, cp);
        header.addView(right, new LinearLayout.LayoutParams(0, -2, 1f));
        page.addView(header);

        offline = Ui.text(this, 12, Ui.MUTED, true);
        offline.setText(R.string.offline);
        offline.setBackground(Ui.round(Ui.CARD, dp(16)));
        offline.setPadding(dp(14), dp(7), dp(14), dp(7));
        offline.setVisibility(View.GONE);
        FrameLayout.LayoutParams op =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        op.bottomMargin = dp(18);
        root.addView(offline, op);

        rows.put("apps", new Row(0, 90));
        rows.put("watch", new Row(R.string.watch, 135));
        rows.put("scenes", new Row(R.string.scenes, 58));
        rows.put("lights", new Row(R.string.lights, 72));
        rows.put("cameras", new Row(R.string.cameras, 135));
        setContentView(root);

        // Going back up to the first row also brings the clock back.
        root.getViewTreeObserver().addOnGlobalFocusChangeListener(new ViewTreeObserver.OnGlobalFocusChangeListener() {
            @Override
            public void onGlobalFocusChanged(View old, View now) {
                if (now == null || page.getChildCount() < 2) return;
                for (ViewParent p = now.getParent(); p != null; p = p.getParent()) {
                    if (p == page.getChildAt(0) || p == page.getChildAt(1)) {
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                scroll.smoothScrollTo(0, 0);
                            }
                        });
                        return;
                    }
                }
            }
        });
    }

    /** A small round button in the top corner. */
    private Tile corner(String icon, int name, final Intent intent) {
        Tile tile = new Tile(this, 20);
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER);
        tile.addView(Ui.icon(this, icon, "apps", Ui.TEXT), p);
        tile.setContentDescription(getString(name));
        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Apps.start(HomeActivity.this, intent);
            }
        });
        return tile;
    }

    private LinearLayout.LayoutParams cornerParams(int left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(40), dp(40));
        p.leftMargin = dp(left);
        return p;
    }

    private TextClock clock(String h24, String h12, float size, int color) {
        TextClock c = new TextClock(this);
        c.setFormat24Hour(h24);
        c.setFormat12Hour(h12);
        c.setTextSize(size);
        c.setTextColor(color);
        c.setIncludeFontPadding(false);
        return c;
    }

    @Override
    protected void onStart() {
        super.onStart();
        installed = Apps.load(this);
        if (data.length() == 0) {
            try {
                // Last known home, so the screen is never empty while connecting.
                data = new JSONObject(Api.prefs(this).getString("last", "{}"));
            } catch (JSONException e) {
                data = new JSONObject();
            }
        }
        show();
        if (Api.paired(this)) {
            live = new Live();
            live.start();
            cameras = new Cameras();
            cameras.start();
            photos = new Photos();
            photos.start();
            NoticeService.start(this);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (live != null) live.end();
        if (cameras != null) cameras.interrupt();
        live = null;
        if (photos != null) photos.interrupt();
        cameras = null;
        photos = null;
        offline.setVisibility(View.GONE);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        toTop();
    }

    @Override
    public void onBackPressed() {
        toTop();
    }

    private void toTop() {
        scroll.smoothScrollTo(0, 0);
        LinearLayout first = rows.get("apps").tiles;
        if (first.getChildCount() > 0) first.getChildAt(0).requestFocus();
    }

    // ---------------------------------------------------------------- drawing

    private void show() {
        JSONArray rgb = data.optJSONArray("accent");
        Ui.setAccent(rgb == null || rgb.length() != 3 ? Ui.DEFAULT_ACCENT
                : 0xFF000000 | (rgb.optInt(0) & 255) << 16 | (rgb.optInt(1) & 255) << 8 | (rgb.optInt(2) & 255));
        showBackground();
        showRows();
        showWeather(data.optJSONObject("weather"));
        showStatus(list("status"));
        showApps();
        showWatch(list("watch"));
        showScenes(list("scenes"));
        showLights(list("lights"));
        showCameras(list("cameras"));
        if (getCurrentFocus() == null || getCurrentFocus() == scroll) toTop();
    }

    private void showBackground() {
        String kind = data.optString("background");
        JSONObject w = data.optJSONObject("weather");
        String condition = w == null ? "" : w.optString("condition");
        String phase = data.optString("phase", "night");
        boolean sky = kind.equals("weather");
        String wanted = sky ? phase + "/" + condition : "color/" + Ui.accent;
        if (!wanted.equals(root.getTag())) {
            root.setTag(wanted);
            root.setBackground(sky ? Ui.grain(this, new Sky(this, phase, condition)) : Ui.background(this));
        }
        if (!kind.equals("photo") && photo.getDrawable() != null) {
            photo.animate().cancel();
            photo.setAlpha(0f);
            photo.setImageDrawable(null);
            photoAt = 0;
        }
    }

    private void showRows() {
        JSONArray wanted = data.optJSONArray("rows");
        List<String> names = new ArrayList<>();
        for (int i = 0; wanted != null && i < wanted.length(); i++) {
            if (rows.containsKey(wanted.optString(i))) names.add(wanted.optString(i));
        }
        // Without apps the TV could not be used.
        if (!names.contains("apps")) names.add(0, "apps");
        if (names.toString().equals(order)) return;
        order = names.toString();
        while (page.getChildCount() > 1) page.removeViewAt(1);
        for (String name : names) page.addView(rows.get(name).box);
    }

    private List<JSONObject> list(String key) {
        List<JSONObject> out = new ArrayList<>();
        JSONArray a = data.optJSONArray(key);
        for (int i = 0; a != null && i < a.length(); i++) {
            if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        }
        return out;
    }

    private static String signature(List<JSONObject> items) {
        StringBuilder s = new StringBuilder();
        for (JSONObject i : items) {
            s.append(i.optString("id")).append('|').append(i.optString("name")).append('|')
                    .append(i.optString("icon")).append('\n');
        }
        return s.append(Ui.accent).toString();
    }

    private void showWeather(JSONObject w) {
        weather.removeAllViews();
        if (w == null) return;
        TextView text = Ui.text(this, 14, Ui.MUTED, false);
        text.setText(w.optString("text"));
        text.setPadding(0, 0, dp(14), 0);
        weather.addView(text);
        weather.addView(Ui.icon(this, weatherIcon(w.optString("condition")), "weather-cloudy", Ui.accent),
                dp(32), dp(32));
        if (!w.isNull("temperature")) {
            TextView t = Ui.text(this, 32, Ui.TEXT, false);
            t.setText(w.optString("temperature"));
            t.setPadding(dp(10), 0, 0, 0);
            weather.addView(t);
        }
    }

    private static String weatherIcon(String condition) {
        switch (condition) {
            case "clear-night": return "weather-night";
            case "partlycloudy": return "weather-partly-cloudy";
            case "exceptional": return "alert-circle-outline";
            default: return "weather-" + condition;
        }
    }

    private void showStatus(List<JSONObject> items) {
        chips.removeAllViews();
        for (JSONObject i : items) {
            LinearLayout chip = new LinearLayout(this);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            boolean on = i.optBoolean("on");
            chip.setBackground(Ui.round(on ? Ui.container : Ui.CARD, dp(17)));
            chip.setPadding(dp(11), 0, dp(14), 0);
            int color = on ? Ui.onContainer : Ui.MUTED;
            chip.addView(Ui.icon(this, i.optString("icon"), domainIcon(i.optString("id")), color), dp(17), dp(17));
            TextView t = Ui.text(this, 13, color, true);
            t.setMaxWidth(dp(190));
            t.setPadding(dp(7), 0, 0, 0);
            t.setText(i.optString("name") + "  " + i.optString("text"));
            chip.addView(t);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -1);
            p.leftMargin = dp(8);
            chips.addView(chip, p);
        }
    }

    private static String domainIcon(String id) {
        switch (id.substring(0, Math.max(0, id.indexOf('.')))) {
            case "person": return "account";
            case "alarm_control_panel": return "shield-home-outline";
            case "vacuum": return "robot-vacuum";
            case "climate": return "thermostat";
            case "cover": return "garage-variant";
            case "lock": return "lock-outline";
            case "light": return "lightbulb-outline";
            case "switch": return "power-socket-de";
            case "scene": return "palette-outline";
            case "script": return "play-circle-outline";
            default: return "home-outline";
        }
    }

    private void showApps() {
        Row row = rows.get("apps");
        List<String> ids = new ArrayList<>();
        JSONArray chosen = data.optJSONArray("apps");
        for (int i = 0; chosen != null && i < chosen.length(); i++) {
            if (installed.containsKey(chosen.optString(i))) ids.add(chosen.optString(i));
        }
        boolean picked = !ids.isEmpty();
        if (!picked) ids.addAll(installed.keySet());
        final String dashboard = data.isNull("dashboard") ? "" : data.optString("dashboard");
        String title = data.isNull("dashboard_name") ? "" : data.optString("dashboard_name");
        final boolean paired = Api.paired(this);
        if (!row.reset(ids + dashboard + title + paired + Ui.accent)) return;

        for (String id : ids) row.add(id, Apps.tile(this, installed.get(id)), dp(160));
        if (!paired) {
            row.add("pair", button("home-assistant", getString(R.string.pair), true, new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(HomeActivity.this, PairActivity.class));
                }
            }), dp(124));
        }
        if (paired && !dashboard.isEmpty()) {
            row.add("dashboard", button("view-dashboard-outline",
                    title.isEmpty() ? getString(R.string.dashboard) : title, true, new Runnable() {
                @Override
                public void run() {
                    startActivity(new Intent(HomeActivity.this, WebActivity.class).putExtra("path", dashboard));
                }
            }), dp(124));
        }
    }

    private Tile button(String icon, String name, boolean strong, final Runnable action) {
        Tile tile = new Tile(this, 18);
        tile.setColor(strong ? Ui.container : Ui.CARD);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.addView(Ui.icon(this, icon, "apps", strong ? Ui.onContainer : Ui.TEXT), dp(28), dp(28));
        TextView t = Ui.text(this, 12, strong ? Ui.onContainer : Ui.MUTED, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(8), dp(9), dp(8), 0);
        t.setText(name);
        box.addView(t);
        tile.addView(box, new FrameLayout.LayoutParams(-1, -1));
        tile.setContentDescription(name);
        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                action.run();
            }
        });
        return tile;
    }

    /** Films and series to go on with, from Jellyfin. */
    private void showWatch(List<JSONObject> items) {
        Row row = rows.get("watch");
        boolean empty = items.isEmpty() || !installed.containsKey(JELLYFIN);
        row.box.setVisibility(empty ? View.GONE : View.VISIBLE);
        if (empty) {
            row.reset("");
            return;
        }
        StringBuilder wanted = new StringBuilder().append(Ui.accent);
        for (JSONObject i : items) wanted.append(i);
        // The first item's progress changes after every film, so the remote stays where it was.
        String focused = null;
        for (Map.Entry<String, View> e : row.byId.entrySet()) if (e.getValue().isFocused()) focused = e.getKey();
        if (!row.reset(wanted.toString())) return;
        final List<String> missing = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (final JSONObject i : items) {
            final String id = i.optString("id");
            ids.add(id);
            Tile tile = new Tile(this, 22);
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImageBitmap(posters.get(id));
            tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
            View shade = new View(this);
            shade.setBackground(new android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x0011131C, 0xE611131C}));
            tile.addView(shade, new FrameLayout.LayoutParams(-1, dp(90), Gravity.BOTTOM));

            LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            words.setPadding(dp(14), 0, dp(14), dp(12));
            TextView title = Ui.text(this, 14, Ui.TEXT, true);
            title.setText(i.optString("title"));
            words.addView(title);
            double progress = i.optDouble("progress", 0);
            StringBuilder more = new StringBuilder();
            if (!i.isNull("season") && !i.isNull("episode")) {
                more.append('S').append(i.optInt("season")).append(" E").append(i.optInt("episode")).append("  ·  ");
            }
            more.append(progress > 0 ? getString(R.string.minutes_left, i.optInt("minutes"))
                    : getString(R.string.next_episode));
            TextView under = Ui.text(this, 12, Ui.MUTED, false);
            under.setPadding(0, dp(4), 0, 0);
            under.setText(more);
            words.addView(under);
            if (progress > 0) {
                LinearLayout bar = new LinearLayout(this);
                bar.setBackground(Ui.round(0x40FFFFFF, dp(2)));
                View done = new View(this);
                done.setBackground(Ui.round(Ui.accent, dp(2)));
                float part = (float) Math.max(.03, Math.min(1, progress));
                bar.addView(done, new LinearLayout.LayoutParams(0, -1, part));
                bar.addView(new View(this), new LinearLayout.LayoutParams(0, -1, 1 - part));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, dp(3));
                bp.topMargin = dp(8);
                words.addView(bar, bp);
            }
            tile.addView(words, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
            tile.setContentDescription(i.optString("title") + ", " + more);
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    ((Tile) v).pulse();
                    watch(id);
                }
            });
            row.add(id, tile, dp(240));
            if (i.optBoolean("image") && !posters.containsKey(id)) missing.add(id);
        }
        posters.keySet().retainAll(ids);
        if (focused != null) {
            View again = row.byId.get(focused);
            if (again == null) again = row.tiles.getChildAt(0);
            again.requestFocus();
        }
        if (!missing.isEmpty()) loadPosters(missing);
    }

    private void loadPosters(final List<String> ids) {
        new Thread() {
            @Override
            public void run() {
                for (final String id : ids) {
                    Bitmap b = null;
                    try {
                        Api.Reply r = api.get("poster/" + id, 15000, false);
                        if (r.code == 200) b = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                    } catch (IOException ignored) {
                        // The title is enough.
                    }
                    final Bitmap picture = b;
                    if (picture == null) continue;
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            View tile = rows.get("watch").byId.get(id);
                            if (tile == null) return;
                            posters.put(id, picture);
                            ImageView image = (ImageView) ((ViewGroup) tile).getChildAt(0);
                            image.setImageBitmap(picture);
                            image.setAlpha(0f);
                            image.animate().alpha(1f).setDuration(250).start();
                        }
                    });
                }
            }
        }.start();
    }

    /** Opens the film's page in Jellyfin; Home Assistant then presses play there. */
    private void watch(final String id) {
        new Thread() {
            @Override
            public void run() {
                try {
                    api.post("watch", new JSONObject().put("id", id));
                } catch (IOException | JSONException ignored) {
                    // The page still opens, with its own play button.
                }
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isDestroyed()) return;
                        Apps.start(HomeActivity.this, new Intent()
                                .setClassName(JELLYFIN, JELLYFIN + ".ui.startup.StartupActivity")
                                .putExtra("ItemId", id.replaceFirst(
                                        "^(.{8})(.{4})(.{4})(.{4})(.{12})$", "$1-$2-$3-$4-$5"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    }
                });
            }
        }.start();
    }

    private void showScenes(List<JSONObject> items) {
        Row row = rows.get("scenes");
        row.box.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        if (!row.reset(signature(items))) return;
        for (final JSONObject i : items) {
            final Tile tile = new Tile(this, 29);
            LinearLayout box = new LinearLayout(this);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(20), 0, dp(24), 0);
            box.addView(Ui.icon(this, i.optString("icon"), domainIcon(i.optString("id")), Ui.accent), dp(22), dp(22));
            TextView t = Ui.text(this, 15, Ui.TEXT, true);
            t.setMaxWidth(dp(200));
            t.setPadding(dp(12), 0, 0, 0);
            t.setText(i.optString("name"));
            box.addView(t);
            tile.addView(box, new FrameLayout.LayoutParams(-2, -1));
            tile.setContentDescription(i.optString("name"));
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    tile.pulse();
                    act(i.optString("id"));
                }
            });
            row.add(i.optString("id"), tile, -2);
        }
    }

    private void showLights(List<JSONObject> items) {
        Row row = rows.get("lights");
        row.box.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        if (row.reset(signature(items))) {
            for (final JSONObject i : items) {
                final Tile tile = new Tile(this, 22);
                LinearLayout box = new LinearLayout(this);
                box.setOrientation(LinearLayout.VERTICAL);
                box.setGravity(Gravity.CENTER_VERTICAL);
                box.setPadding(dp(16), 0, dp(14), 0);
                box.addView(new ImageView(this), dp(22), dp(22));
                TextView t = Ui.text(this, 13, Ui.TEXT, true);
                t.setPadding(0, dp(8), 0, 0);
                t.setText(i.optString("name"));
                box.addView(t);
                tile.addView(box, new FrameLayout.LayoutParams(-1, -1));
                tile.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        tile.pulse();
                        // Shown at once; the real state follows from Home Assistant.
                        paintLight(tile, i, !Boolean.TRUE.equals(tile.getTag()));
                        act(i.optString("id"));
                    }
                });
                row.add(i.optString("id"), tile, dp(150));
            }
        }
        for (JSONObject i : items) paintLight((Tile) row.byId.get(i.optString("id")), i, i.optBoolean("on"));
    }

    private void paintLight(Tile tile, JSONObject item, boolean on) {
        if (tile == null) return;
        tile.setTag(on);
        tile.setColor(on ? Ui.container : Ui.CARD);
        LinearLayout box = (LinearLayout) tile.getChildAt(0);
        Ui.setIcon((ImageView) box.getChildAt(0), item.optString("icon"),
                on ? "lightbulb" : domainIcon(item.optString("id")), on ? Ui.accent : Ui.MUTED);
        ((TextView) box.getChildAt(1)).setTextColor(on ? Ui.onContainer : Ui.TEXT);
        tile.setContentDescription(item.optString("name"));
    }

    private void showCameras(List<JSONObject> items) {
        Row row = rows.get("cameras");
        row.box.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
        if (!row.reset(signature(items))) return;
        final String[] ids = new String[items.size()];
        final String[] names = new String[items.size()];
        for (int n = 0; n < items.size(); n++) {
            ids[n] = items.get(n).optString("id");
            names[n] = items.get(n).optString("name");
        }
        for (int n = 0; n < ids.length; n++) {
            final int index = n;
            Tile tile = new Tile(this, 22);
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(image, new FrameLayout.LayoutParams(-1, -1));
            TextView t = Ui.text(this, 12, Ui.TEXT, true);
            t.setText(names[n]);
            t.setBackground(Ui.round(0xB31D1F29, dp(13)));
            t.setPadding(dp(11), dp(6), dp(11), dp(6));
            FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.BOTTOM);
            p.setMargins(dp(10), 0, dp(10), dp(10));
            tile.addView(t, p);
            tile.setContentDescription(names[n]);
            tile.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startActivity(new Intent(HomeActivity.this, CameraActivity.class)
                            .putExtra("ids", ids).putExtra("names", names).putExtra("index", index));
                }
            });
            row.add(ids[n], tile, dp(240));
        }
    }

    // ---------------------------------------------------------------- Home Assistant

    private void act(final String id) {
        new Thread() {
            @Override
            public void run() {
                int code = 0;
                try {
                    code = api.post("action", new JSONObject().put("id", id)).code;
                } catch (IOException | JSONException ignored) {
                    // Reported below.
                }
                if (code == 200) return;
                ui.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(HomeActivity.this, R.string.failed, Toast.LENGTH_SHORT).show();
                        show();
                    }
                });
            }
        }.start();
    }

    /** Waits for changes while the home screen is visible. */
    private final class Live extends Thread {
        private volatile boolean stopped;

        void end() {
            stopped = true;
            interrupt();
            // Closing a socket is network work, which is not allowed on the main thread.
            new Thread() {
                @Override
                public void run() {
                    api.cancel();
                }
            }.start();
        }

        @Override
        public void run() {
            long rev = 0;
            int fails = 0;
            boolean told = false;
            while (!stopped) {
                try {
                    if (!told) {
                        tellApps();
                        told = true;
                    }
                    Api.Reply r = api.get("live?rev=" + rev, 40000, true);
                    if (stopped) return;
                    if (r.code == 200) {
                        final JSONObject next = new JSONObject(r.text());
                        rev = next.optLong("rev");
                        Api.prefs(HomeActivity.this).edit().putString("last", next.toString()).apply();
                        post(next);
                    } else if (r.code == 401) {
                        // Removed in Home Assistant: offer pairing again.
                        Api.prefs(HomeActivity.this).edit().putBoolean("paired", false).apply();
                        post(null);
                        return;
                    } else if (r.code != 204) {
                        throw new IOException("HTTP " + r.code);
                    }
                    if (fails > 0) offline(false);
                    fails = 0;
                } catch (IOException | JSONException e) {
                    if (stopped) return;
                    if (++fails == 2) offline(true);
                    try {
                        Thread.sleep(Math.min(30, 1 << Math.min(fails, 5)) * 1000L);
                    } catch (InterruptedException stop) {
                        return;
                    }
                }
            }
        }

        private void post(final JSONObject next) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (stopped) return;
                    if (next != null) data = next;
                    show();
                }
            });
        }

        private void offline(final boolean show) {
            ui.post(new Runnable() {
                @Override
                public void run() {
                    if (!stopped) offline.setVisibility(show ? View.VISIBLE : View.GONE);
                }
            });
        }

        /** The names shown in the integration's options. */
        private void tellApps() throws IOException, JSONException {
            JSONArray apps = new JSONArray();
            for (Apps.App a : installed.values()) apps.put(new JSONObject().put("id", a.id).put("name", a.name));
            String text = apps.toString();
            if (text.equals(Api.prefs(HomeActivity.this).getString("apps_sent", ""))) return;
            if (api.post("apps", new JSONObject().put("apps", apps)).code == 200) {
                Api.prefs(HomeActivity.this).edit().putString("apps_sent", text).apply();
            }
        }
    }

    /** Still pictures for the camera row, one at a time. */
    private final class Cameras extends Thread {
        @Override
        public void run() {
            try {
                while (!isInterrupted()) {
                    Set<String> ids = new HashSet<>();
                    for (JSONObject i : list("cameras")) ids.add(i.optString("id"));
                    for (final String id : ids) {
                        if (isInterrupted()) return;
                        Bitmap b = null;
                        try {
                            Api.Reply r = api.get("camera/" + Uri.encode(id) + "?width=480", 12000, false);
                            if (r.code == 200) b = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                        } catch (IOException ignored) {
                            // The previous picture stays.
                        }
                        final Bitmap picture = b;
                        if (picture != null) {
                            ui.post(new Runnable() {
                                @Override
                                public void run() {
                                    View tile = rows.get("cameras").byId.get(id);
                                    if (tile != null) {
                                        ((ImageView) ((ViewGroup) tile).getChildAt(0)).setImageBitmap(picture);
                                    }
                                }
                            });
                        }
                    }
                    Thread.sleep(ids.isEmpty() ? 2000 : CAMERA_EVERY_MS);
                }
            } catch (InterruptedException stop) {
                // The home screen was left.
            }
        }
    }

    /** The owner's photos behind everything, a new one now and then. */
    private final class Photos extends Thread {
        @Override
        public void run() {
            try {
                while (!isInterrupted()) {
                    long now = android.os.SystemClock.elapsedRealtime();
                    if (data.optString("background").equals("photo")
                            && (photoAt == 0 || now - photoAt > PHOTO_EVERY_MS)) {
                        Bitmap b = null;
                        try {
                            Api.Reply r = api.get("photo", 30000, false);
                            if (r.code == 200) b = BitmapFactory.decodeByteArray(r.body, 0, r.body.length);
                        } catch (IOException ignored) {
                            // Tried again below.
                        }
                        final Bitmap picture = b;
                        if (picture == null) {
                            Thread.sleep(30000);
                            continue;
                        }
                        photoAt = now;
                        ui.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!data.optString("background").equals("photo")) return;
                                photo.animate().alpha(0f).setDuration(photo.getDrawable() == null ? 0 : 500)
                                        .withEndAction(new Runnable() {
                                            @Override
                                            public void run() {
                                                photo.setImageBitmap(picture);
                                                photo.animate().alpha(1f).setDuration(900).start();
                                            }
                                        }).start();
                            }
                        });
                    }
                    Thread.sleep(2000);
                }
            } catch (InterruptedException stop) {
                // The home screen was left.
            }
        }
    }
}

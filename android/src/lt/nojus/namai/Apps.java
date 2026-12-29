package lt.nojus.namai;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.AsyncTask;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Installed TV apps and their tiles. */
final class Apps {
    static final class App {
        final String id;
        final String name;
        final ResolveInfo info;

        App(String id, String name, ResolveInfo info) {
            this.id = id;
            this.name = name;
            this.info = info;
        }
    }

    private Apps() {}

    /** Package name to app, sorted by name. */
    static Map<String, App> load(Context c) {
        PackageManager pm = c.getPackageManager();
        Map<String, App> found = new LinkedHashMap<>();
        for (String category : new String[] {Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER}) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(category), 0)) {
                String id = r.activityInfo.packageName;
                if (id.equals(c.getPackageName()) || found.containsKey(id)) continue;
                found.put(id, new App(id, String.valueOf(r.loadLabel(pm)), r));
            }
        }
        List<App> list = new ArrayList<>(found.values());
        final Collator collator = Collator.getInstance();
        Collections.sort(list, new Comparator<App>() {
            @Override
            public int compare(App a, App b) {
                return collator.compare(a.name, b.name);
            }
        });
        found.clear();
        for (App a : list) found.put(a.id, a);
        return found;
    }

    static void open(Activity a, String id) {
        start(a, intent(a, id));
    }

    static Intent intent(Context c, String id) {
        PackageManager pm = c.getPackageManager();
        Intent i = pm.getLeanbackLaunchIntentForPackage(id);
        return i != null ? i : pm.getLaunchIntentForPackage(id);
    }

    static void start(Activity a, Intent i) {
        try {
            if (i != null) {
                a.startActivity(i);
                return;
            }
        } catch (RuntimeException ignored) {
            // Shown below.
        }
        Toast.makeText(a, R.string.failed, Toast.LENGTH_SHORT).show();
    }

    static Tile tile(final Activity a, final App app) {
        final Tile tile = new Tile(a, 18);
        tile.setContentDescription(app.name);

        final LinearLayout plain = new LinearLayout(a);
        plain.setGravity(Gravity.CENTER);
        plain.setOrientation(LinearLayout.VERTICAL);
        final ImageView icon = new ImageView(a);
        plain.addView(icon, Ui.dp(a, 38), Ui.dp(a, 38));
        TextView label = Ui.text(a, 13, Ui.TEXT, true);
        label.setGravity(Gravity.CENTER);
        label.setPadding(Ui.dp(a, 10), Ui.dp(a, 8), Ui.dp(a, 10), 0);
        label.setText(app.name);
        plain.addView(label);
        tile.addView(plain, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final ImageView banner = new ImageView(a);
        banner.setScaleType(ImageView.ScaleType.CENTER_CROP);
        banner.setAlpha(0f);
        tile.addView(banner, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        new AsyncTask<Void, Void, Drawable[]>() {
            @Override
            protected Drawable[] doInBackground(Void... none) {
                PackageManager pm = a.getPackageManager();
                Drawable wide = null;
                try {
                    wide = app.info.activityInfo.loadBanner(pm);
                    if (wide == null) wide = pm.getApplicationBanner(app.id);
                } catch (PackageManager.NameNotFoundException ignored) {
                    // Removed meanwhile.
                }
                return new Drawable[] {wide, wide == null ? app.info.loadIcon(pm) : null};
            }

            @Override
            protected void onPostExecute(Drawable[] art) {
                if (art[0] != null) {
                    banner.setImageDrawable(art[0]);
                    banner.animate().alpha(1f).setDuration(150).start();
                    plain.setVisibility(View.INVISIBLE);
                } else {
                    icon.setImageDrawable(art[1]);
                }
            }
        }.executeOnExecutor(AsyncTask.THREAD_POOL_EXECUTOR);

        tile.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                open(a, app.id);
            }
        });
        tile.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                start(a, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.id)));
                return true;
            }
        });
        return tile;
    }
}

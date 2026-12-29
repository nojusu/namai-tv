package lt.nojus.namai;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.io.IOException;
import java.io.OutputStream;

/** Installs the newer app Home Assistant has. Android accepts it only with the same signature. */
public class Updater extends BroadcastReceiver {
    private static final int USER_ACTION_NOT_REQUIRED = 2; // API 31
    private static final int FLAG_MUTABLE = 1 << 25; // API 31
    private static boolean busy;

    static String version(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    static synchronized void start(final Context c, final Api api) {
        if (busy) return;
        busy = true;
        new Thread() {
            @Override
            public void run() {
                try {
                    Api.Reply r = api.get("app", 60000, false);
                    if (r.code != 200) throw new IOException("HTTP " + r.code);
                    install(c, r.body);
                } catch (IOException | RuntimeException e) {
                    Log.w("NamaiTV", "Not updated", e);
                } finally {
                    synchronized (Updater.class) {
                        busy = false;
                    }
                }
            }
        }.start();
    }

    private static void install(Context c, byte[] app) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
        try {
            PackageInstaller.SessionParams.class.getMethod("setRequireUserAction", int.class)
                    .invoke(params, USER_ACTION_NOT_REQUIRED);
        } catch (ReflectiveOperationException e) {
            // Older Android asks on the screen.
        }
        int id = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(id);
        try {
            try (OutputStream out = session.openWrite("app", 0, app.length)) {
                out.write(app);
                session.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? FLAG_MUTABLE : 0);
            session.commit(PendingIntent.getBroadcast(c, id, new Intent(c, Updater.class), flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            session.abandon();
            throw e;
        } finally {
            session.close();
        }
    }

    @Override
    public void onReceive(Context c, Intent i) {
        int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
            if (ask != null) c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            Log.w("NamaiTV", "Not updated: " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
        }
    }
}

package lt.nojus.namai;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Messages from Home Assistant work without opening the home screen first. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        String action = i == null ? null : i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            NoticeService.start(c);
        }
    }
}

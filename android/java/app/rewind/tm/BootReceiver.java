package app.rewind.tm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Re-arms the cleanup alarm after boot, update or clock change. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        Prefs.reload(c);
        CleanupScheduler.schedule(c);
    }
}

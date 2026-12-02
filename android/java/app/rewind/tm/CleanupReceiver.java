package app.rewind.tm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/** Applies retention + count cap, or produces the daily encrypted backup. */
public class CleanupReceiver extends BroadcastReceiver {
    private static final String TAG = "RewindCleanup";

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            Prefs.reload(c);
            if (BackupWorker.ACTION_BACKUP.equals(i.getAction())) {
                BackupWorker.auto(c);
                return;
            }
            Store s = Store.get(c);
            int n = s.cleanup(Prefs.retentionDays(), Prefs.starExempt());
            n += s.enforceMaxCats(c);
            if (n > 0) {
                Log.i(TAG, "removed " + n + " expired records");
                c.sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                        .setPackage(c.getPackageName()));
            }
        } catch (Throwable t) {
            Log.w(TAG, "skipped: " + t);
        }
        CleanupScheduler.schedule(c);
    }
}

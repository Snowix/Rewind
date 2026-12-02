package app.rewind.tm;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

/**
 * Periodic inexact cleanup + encrypted backup alarms.
 *
 * There is no user-facing "execution time" any more. The system picks a
 * battery-friendly window once per day; CleanupReceiver decides what is
 * expired purely from the retention days and the per-category record caps.
 */
public final class CleanupScheduler {
    private static final int REQ_CLEANUP = 7101;
    private static final int REQ_BACKUP = 7102;
    public static final String ACTION_CLEANUP = "app.rewind.tm.CLEANUP";

    private CleanupScheduler() {}

    private static PendingIntent pi(Context c, int req, String action) {
        Intent i = new Intent(c, CleanupReceiver.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (android.os.Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, req, i, flags);
    }

    public static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Prefs.reload(c);

        /* First run one day from now, then daily in a system-chosen inexact
           window. Retention is measured in days, so no clock time is needed. */
        long first = System.currentTimeMillis() + AlarmManager.INTERVAL_DAY;

        PendingIntent clean = pi(c, REQ_CLEANUP, ACTION_CLEANUP);
        am.cancel(clean);
        if (Prefs.cleanupEnabled()) {
            try {
                am.setInexactRepeating(AlarmManager.RTC_WAKEUP, first,
                        AlarmManager.INTERVAL_DAY, clean);
            } catch (Exception ignored) { }
        }

        PendingIntent backup = pi(c, REQ_BACKUP, BackupWorker.ACTION_BACKUP);
        am.cancel(backup);
        if (Prefs.autoBackup() || Prefs.webdavEnabled()) {
            try {
                am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                        first + 3600_000L, AlarmManager.INTERVAL_DAY, backup);
            } catch (Exception ignored) { }
        }
    }
}

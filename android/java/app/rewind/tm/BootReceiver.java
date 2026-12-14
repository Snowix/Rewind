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
        /* 常驻通知栏与 SyncClipboard 轮询在重启后按设置自行恢复 */
        try { QuickService.sync(c); } catch (Throwable ignored) { }
        try { SyncClipboard.configure(c); } catch (Throwable ignored) { }
    }
}

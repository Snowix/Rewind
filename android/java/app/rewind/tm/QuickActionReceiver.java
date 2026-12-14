package app.rewind.tm;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

/** 常驻通知栏快捷动作的接收器：只负责切换采集开关。 */
public class QuickActionReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        try {
            if (c == null || intent == null) return;
            String a = intent.getAction();
            if (QuickService.ACTION_TOGGLE.equals(a)) {
                Prefs.reload(c);
                boolean wasOn = Prefs.captureSetting();
                Prefs.setSetting(c, "enabled", !wasOn);
                QuickService.refresh(c);
                /* 采集开关不是数据变动：不带 EXTRA_CATS，同步接收器会跳过 */
                try {
                    c.sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                            .setPackage(c.getPackageName()));
                } catch (Throwable ignored) { }
                toast(c.getApplicationContext(), wasOn ? "拾光机：采集已暂停" : "拾光机：采集已开启");
            }
        } catch (Throwable ignored) { }
    }

    private static void toast(Context c, String msg) {
        try { Toast.makeText(c, msg, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }
}

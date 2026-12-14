package app.rewind.tm;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 常驻通知栏（公开版）：只保留采集开关一个快捷动作。
 * 开启「设置 → 采集 → 常驻通知栏」后由 Bridge 拉起；关闭时停掉。
 * Android 14+ 前台服务必须声明类型，这里使用 specialUse 并在 Manifest 里说明用途。
 */
public class QuickService extends Service {
    private static final String TAG = "RewindQuick";
    private static final String CHANNEL = "rewind_quick_v3";
    public static final int NOTIF_ID = 7101;

    public static final String ACTION_TOGGLE = "app.rewind.tm.QUICK_TOGGLE";

    @Override public void onCreate() {
        super.onCreate();
        try {
            createChannel();
            try {
                if (Build.VERSION.SDK_INT >= 34)
                    startForeground(NOTIF_ID, build(this),
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                else startForeground(NOTIF_ID, build(this));
            } catch (Throwable t) {
                try { startForeground(NOTIF_ID, build(this)); }
                catch (Throwable t2) { Log.w(TAG, "startForeground: " + t2); }
            }
        } catch (Throwable t) { Log.w(TAG, "onCreate: " + t); }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        try { Prefs.reload(this); refresh(this); }
        catch (Throwable t) { Log.w(TAG, "onStartCommand: " + t); }
        return START_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        try { stopForeground(true); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    /** 依据设置启动或停止常驻通知；所有异常都吞掉，绝不因 OEM 差异导致闪退。 */
    public static void sync(Context c) {
        try {
            if (c == null) return;
            Prefs.reload(c);
            Intent i = new Intent(c, QuickService.class);
            if (Prefs.persistentNotification()) {
                if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
                else c.startService(i);
            } else {
                c.stopService(i);
            }
        } catch (Throwable t) { Log.w(TAG, "sync: " + t); }
    }

    /** 采集开关状态变化后刷新通知文案。 */
    public static void refresh(Context c) {
        try {
            if (c == null || !Prefs.persistentNotification()) return;
            NotificationManager nm =
                    (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, build(c));
        } catch (Throwable t) { Log.w(TAG, "refresh: " + t); }
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm =
                (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null || nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL,
                str(this, "quick_channel", "快捷控制"), NotificationManager.IMPORTANCE_LOW);
        ch.setDescription(str(this, "quick_channel_desc", "常驻快捷图标：暂停 / 恢复采集"));
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    /** 该工程用纯 aapt2/javac 手工构建，不生成 R.java；按名称安全取资源。 */
    private static int resId(Context c, String type, String name) {
        try { return c.getResources().getIdentifier(name, type, c.getPackageName()); }
        catch (Throwable t) { return 0; }
    }
    private static String str(Context c, String name, String fallback) {
        int id = resId(c, "string", name);
        if (id == 0) return fallback;
        try { return c.getString(id); } catch (Throwable t) { return fallback; }
    }
    private static int icon(Context c, String name, int fallback) {
        int id = resId(c, "drawable", name);
        return id == 0 ? fallback : id;
    }

    private static PendingIntent pi(Context c, int req, String action) {
        Intent i = new Intent(c, QuickActionReceiver.class).setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(c, req, i, flags);
    }

    static Notification build(Context c) {
        boolean on = Prefs.captureSetting();
        /* 常驻通知只在通知栏里出现，状态栏不留图标：使用全透明占位图。 */
        int small = icon(c, "ic_notif_blank", android.R.drawable.ic_dialog_info);
        int captureIcon = icon(c, "ic_notif_capture", android.R.drawable.ic_media_pause);
        String title = str(c, "quick_title", "拾光机");
        String status = str(c, on ? "quick_status_on" : "quick_status_off",
                on ? "正在记录" : "已暂停采集");
        Intent open = new Intent(c, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int of = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) of |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent content = PendingIntent.getActivity(c, 0, open, of);

        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(small)
                .setContentTitle(title)
                .setContentText(status)
                .setContentIntent(content)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setColor(0xFF5B63E6)
                .setShowWhen(true)
                .setWhen(System.currentTimeMillis())
                .setPriority(Notification.PRIORITY_LOW)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC);
        try {
            int lid = resId(c, "mipmap", "ic_launcher");
            if (lid != 0)
                b.setLargeIcon(android.graphics.BitmapFactory.decodeResource(c.getResources(), lid));
        } catch (Throwable t) { Log.w(TAG, "largeIcon: " + t); }

        String capLabel = str(c, on ? "quick_capture" : "quick_capture_restore", on ? "暂停" : "恢复");
        try {
            b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(c, captureIcon),
                    capLabel, pi(c, 1, ACTION_TOGGLE)).build());
        } catch (Throwable t) { Log.w(TAG, "actions: " + t); }
        return b.build();
    }
}

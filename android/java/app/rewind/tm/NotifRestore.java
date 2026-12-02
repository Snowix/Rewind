package app.rewind.tm;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** Re-posts an archived notification into the system shade. */
public final class NotifRestore {
    private static final String CHANNEL = "rewind_restore";

    private NotifRestore() {}

    public static boolean canPost(Context c) {
        if (Build.VERSION.SDK_INT < 33) return true;
        try {
            return c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    public static void restore(Context c, long id) throws Exception {
        String[] d = Store.get(c).notificationDetail(id);
        if (d[0].isEmpty() && d[1].isEmpty()) throw new IllegalStateException("通知记录已不存在");
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) throw new IllegalStateException("通知服务不可用");
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "拾光机 · 恢复的通知",
                    NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("把归档的通知重新放回通知栏");
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL) : new Notification.Builder(c);
        String title = d[0].isEmpty() ? "拾光机 · 恢复的通知" : d[0];
        String body = d[1].isEmpty() ? title : d[1];
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setAutoCancel(true)
                .setWhen(System.currentTimeMillis());
        nm.notify((int) (id & 0x7fffffff), b.build());
    }
}

package app.rewind.tm;

import android.app.Notification;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

/** Records notification title/text locally and files it into a category. */
public class NotifyListener extends NotificationListenerService {
    private static final String TAG = "RewindNotify";
    /** 自动化「关闭这条通知」要用到服务实例本身。 */
    private static volatile NotifyListener INSTANCE;

    /* 系统「正在其他应用上层显示」是 pkg=android 发的
       ONGOING_EVENT | LOCAL_ONLY 常驻通知（tag =
       com.android.server.wm.AlertWindowNotification - <包名>）。
       cancelNotification() 对这种系统常驻通知无效 —— 实测真机上撤销后记录仍在。
       通知监听提供的 snoozeNotification(key, 时长) 会把它移进系统的 snooze 列表，
       通知栏不再显示；本机上其它悬浮球类应用也是这么处理的。 */
    private static final long OVERLAY_SNOOZE_MS = 365L * 24L * 60L * 60L * 1000L;

    @Override public void onListenerConnected() {
        INSTANCE = this;
        /* 用户刚开启通知使用权时，那条提示多半早就挂在通知栏上了，
           不会再走 onNotificationPosted —— 主动扫一遍休眠掉。 */
        suppressOverlayHints();
    }

    @Override public void onNotificationRemoved(StatusBarNotification sbn) { }

    @Override public void onListenerDisconnected() {
        if (INSTANCE == this) INSTANCE = null;
    }

    /** 只认「系统为本应用悬浮窗」发的那一条，别的通知一律不动。
     *  尤其不能按中文文案一把抓 —— 其它悬浮窗应用也会发同样措辞的提示。 */
    private boolean isOurOverlayHint(StatusBarNotification s, String title, String body) {
        if (s == null) return false;
        String tag = s.getTag();
        if (tag != null && tag.contains("AlertWindowNotification")
                && tag.endsWith(getPackageName())) return true;
        if (!"android".equals(s.getPackageName())) return false;
        Notification n = s.getNotification();
        if (n != null && n.extras != null) {
            try {
                CharSequence[] fa = n.extras.getCharSequenceArray("android.foregroundApps");
                if (fa != null) {
                    for (CharSequence c : fa) {
                        if (c != null && getPackageName().contentEquals(c)) return true;
                    }
                }
            } catch (Throwable ignored) { }
        }
        /* 兜底：文案命中，且标题里带本应用名（避免误伤别的应用）。 */
        return isOverlayHint(title, body) && (title + " " + body).contains("拾光机");
    }

    /** 长时间休眠；只有 snooze 不可用时才退回撤销。
     *  注意不能两个都调：cancelNotification() 会把刚建立的 snooze 记录一起清掉。 */
    private void suppressOverlayHint(StatusBarNotification s) {
        if (s == null) return;
        String key = s.getKey();
        if (key == null || key.isEmpty()) return;
        boolean snoozed = false;
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                snoozeNotification(key, OVERLAY_SNOOZE_MS);
                snoozed = true;
            } catch (Throwable t) {
                Log.w(TAG, "snooze overlay hint: " + t);
            }
        }
        if (!snoozed) {
            try { cancelNotification(key); } catch (Throwable ignored) { }
        }
    }

    /** 扫描当前通知栏，休眠系统为悬浮窗发的常驻提示。 */
    private void suppressOverlayHints() {
        try {
            StatusBarNotification[] list = getActiveNotifications();
            if (list == null) return;
            for (StatusBarNotification s : list) {
                if (s == null) continue;
                Notification n = s.getNotification();
                Bundle ex = n == null ? null : n.extras;
                String t = ex == null ? "" : text(ex.getCharSequence(Notification.EXTRA_TITLE));
                String b = ex == null ? "" : text(ex.getCharSequence(Notification.EXTRA_TEXT));
                if (!isOurOverlayHint(s, t, b)) continue;
                suppressOverlayHint(s);
            }
        } catch (Throwable t) { Log.w(TAG, "clear overlay hints: " + t); }
    }

    /** 供「打开通知栏权限」/「开启悬浮球」入口调用：已连接就立刻清，没连接就请求重绑。 */
    public static void clearOverlayHintsNow(Context c) {
        NotifyListener s = INSTANCE;
        if (s != null) {
            s.suppressOverlayHints();
            /* 系统可能在我们扫描之后才把提示 post 出来，延时再补一刀。 */
            try {
                new Handler(Looper.getMainLooper()).postDelayed(s::suppressOverlayHints, 1200);
            } catch (Throwable ignored) { }
            return;
        }
        try { requestRebind(new ComponentName(c, NotifyListener.class)); }
        catch (Throwable t) { Log.w(TAG, "rebind: " + t); }
    }

    /** 按通知 key 撤销（需要通知使用权，已授权才行）。 */
    public static boolean cancelKey(String key) {
        NotifyListener s = INSTANCE;
        if (s == null || key == null || key.isEmpty()) return false;
        try { s.cancelNotification(key); return true; }
        catch (Throwable t) { Log.w(TAG, "cancel: " + t); return false; }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null) return;
            Notification n = sbn.getNotification();
            if (n == null) return;
            Bundle ex = n.extras;
            String title = ex == null ? "" : text(ex.getCharSequence(Notification.EXTRA_TITLE));
            String body = ex == null ? "" : text(ex.getCharSequence(Notification.EXTRA_TEXT));
            /* 悬浮球一开，系统会常驻一条「正在其他应用上层显示」的提示。
               它不是本应用发的，靠通知使用权的 snooze 把它长期休眠；
               判断要放在包名过滤和黑名单之前，系统包被拉黑时也照样处理。 */
            if (isOurOverlayHint(sbn, title, body)) {
                suppressOverlayHint(sbn);
                return;
            }
            /* 自动化是独立开关，不再要求「记录通知」也打开；但敏感词与黑名单
               仍然先生效 —— 被排除的内容不该流进任何一条链路。 */
            String pkg = sbn.getPackageName();
            if (pkg == null || getPackageName().equals(pkg)) return;
            if (Prefs.isNotifyBlocked(this, pkg)) return; // 用户已把该应用加入黑名单
            if ((n.flags & Notification.FLAG_ONGOING_EVENT) != 0) return; // 常驻系统通知
            if (ex == null) return;
            String big = text(ex.getCharSequence(Notification.EXTRA_BIG_TEXT));
            if (big.length() > body.length()) body = big;
            if (title.isEmpty() && body.isEmpty()) return;
            if (title.length() > 300) title = title.substring(0, 300);
            if (body.length() > 2000) body = body.substring(0, 2000);
            for (String w : Prefs.sensitiveWords()) {
                if (!TextUtils.isEmpty(w) && (title.contains(w) || body.contains(w))) return;
            }
            String cat = classify(pkg, title + " " + body);
            if (!Prefs.notificationCapture()) return;
            long id = Store.get(this).addNotification(pkg, title, body, cat,
                    sbn.getPostTime() > 0 ? sbn.getPostTime() : System.currentTimeMillis());
            if (id > 0) sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                    .putExtra(StenographerService.EXTRA_CATS, "notifications")
                    .setPackage(getPackageName()));
        } catch (Throwable t) {
            Log.w(TAG, "notification ignored: " + t);
        }
    }

    private static String text(CharSequence cs) { return cs == null ? "" : cs.toString().trim(); }

    /** 「正在其他应用上层显示」这类系统提示的识别。只有内容里出现这串固定说法才算，
     *  避免误撤用户自己的通知。 */
    static boolean isOverlayHint(String title, String body) {
        String s = (title == null ? "" : title) + " " + (body == null ? "" : body);
        return s.contains("在其他应用上层显示") || s.contains("在其他应用的上层显示")
                || s.toLowerCase().contains("display over other apps");
    }

    static String classify(String pkg, String body) {
        String p = pkg.toLowerCase();
        String b = body.toLowerCase();
        if (b.contains("验证码") || b.contains("校验码") || b.contains("动态码")
                || b.contains("one-time") || b.contains("otp") || b.matches(".*\\b\\d{4,8}\\b.*"))
            return "otp";
        if (p.contains("bank") || p.contains("alipay") || p.contains("pay") || p.contains("icbc")
                || p.contains("ccb") || p.contains("abc") || b.contains("支付") || b.contains("银行")
                || b.contains("余额") || b.contains("转账")) return "finance";
        if (p.contains("wechat") || p.contains("tencent.mm") || p.contains("qq") || p.contains("sms")
                || p.contains("mms") || p.contains("telegram") || p.contains("whatsapp")
                || p.contains("messenger") || p.contains("line") || p.contains("weibo"))
            return "social";
        if (p.contains("feishu") || p.contains("lark") || p.contains("dingtalk") || p.contains("slack")
                || p.contains("teams") || p.contains("mail") || p.contains("gmail")
                || p.contains("outlook") || p.contains("wework") || p.contains("notion"))
            return "work";
        if (p.startsWith("android") || p.startsWith("com.android") || p.contains("systemui"))
            return "system";
        return "other";
    }

    public static boolean isEnabled(Context c) {
        try {
            String raw = Settings.Secure.getString(c.getContentResolver(),
                    "enabled_notification_listeners");
            if (raw == null || raw.isEmpty()) return false;
            ComponentName me = new ComponentName(c, NotifyListener.class);
            for (String part : raw.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (me.equals(cn) || (cn != null && me.getPackageName().equals(cn.getPackageName())
                        && me.getClassName().equals(cn.getClassName()))) return true;
            }
        } catch (Exception e) { Log.w(TAG, "listener check: " + e); }
        return false;
    }
}

package app.rewind.tm;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.util.Log;

/**
 * 桌面图标与「配色风格」一一对应。
 *
 * 15 个 activity-alias（见 AndroidManifest 的 .LaunchXxx）各自引用一套自适应图标，
 * 任何时刻只允许一个 enabled —— 桌面因此始终只有一枚图标，且图标就是当前配色的 logo。
 *
 * 顺序必须是「先 enable 目标、再 disable 旧的那个」：反过来会出现瞬间零图标，
 * 部分启动器会把这枚图标从桌面删掉。日常只动两个 component；只有首次（没有记录）
 * 才全量扫一遍，用来对齐升级前遗留的状态。
 *
 * **不能在前台直接 disable 当前任务所用的 alias**。任务的基础 Intent 就是这个
 * alias，一旦它被 disable，ActivityManager 会把整个任务移除 —— 用户看到的就是
 * 「换图标时软件被强行关闭」。所以那个 alias 先记成 pending，等用户离开应用
 * （MainActivity.onUserLeaveHint → flushPending）再补关。
 */
public final class IconSwitch {
    private static final String TAG = "RewindIcon";

    /** palette key → alias 类名后缀，顺序与 AndroidManifest 一致 */
    private static final String[][] MAP = {
            {"sand", "Sand"},
            {"ink", "Ink"},
            {"rose", "Rose"},
            {"lavender", "Lavender"},
            {"sunset", "Sunset"},
            {"slate", "Slate"},
            {"cocoa", "Cocoa"},
            {"aurora", "Aurora"},
            {"mist", "Mist"},
            {"ocean", "Ocean"},
            {"forest", "Forest"},
            {"sky", "Sky"},
            {"plum", "Plum"},
            {"olive", "Olive"},
            {"lightspeed", "Lightspeed"}
    };

    private IconSwitch() {}

    private static String capOf(String palette) {
        for (String[] m : MAP) if (m[0].equals(palette)) return m[1];
        return null;
    }

    public static void apply(Context c, String palette) {
        if (c == null || palette == null || palette.length() == 0) return;
        String target = capOf(palette);
        if (target == null) target = "Olive"; // 未知配色回落到默认的 12 号（沙漏金砂）

        String prev = Prefs.iconPalette(c);
        if (target.equals(prev)) {
            /* 上次被推迟关闭的别名，趁这次对齐补上 */
            flushPending(c);
            return;
        }

        try {
            PackageManager pm = c.getPackageManager();
            String pkg = c.getPackageName();
            String launcher = launchingAlias(c);

            // 1) 先点亮目标
            pm.setComponentEnabledSetting(cn(pkg, target),
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP);

            // 2) 再关多余的；当前任务的入口要推迟到离开应用之后
            boolean scanAll = prev.length() == 0;
            String deferred = "";
            for (String[] m : MAP) {
                if (m[1].equals(target)) continue;
                if (!scanAll && !m[1].equals(prev)) continue;
                if (m[1].equals(launcher)) { deferred = m[1]; continue; }
                disable(pm, pkg, m[1]);
            }
            if (!deferred.isEmpty()) Prefs.setIconPending(c, deferred);

            Prefs.setIconPalette(c, target);
            Log.i(TAG, "launcher icon -> " + target + " (from " + (prev.length() == 0 ? "none" : prev)
                    + (deferred.isEmpty() ? "" : ", deferred " + deferred) + ")");
        } catch (Throwable t) {
            Log.w(TAG, "switch icon failed: " + t);
        }
    }

    /** 把推迟关闭的别名补关（用户已经离开应用，此时不会把界面带走）。 */
    public static void flushPending(Context c) {
        if (c == null) return;
        String pending = Prefs.iconPending(c);
        if (pending == null || pending.length() == 0) return;
        String cur = Prefs.iconPalette(c);
        if (pending.equals(cur)) { Prefs.setIconPending(c, ""); return; }
        try {
            disable(c.getPackageManager(), c.getPackageName(), pending);
            Prefs.setIconPending(c, "");
        } catch (Throwable t) {
            Log.w(TAG, "flush pending icon failed: " + t);
        }
    }

    private static void disable(PackageManager pm, String pkg, String cap) {
        try {
            pm.setComponentEnabledSetting(cn(pkg, cap),
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP);
        } catch (Throwable ignored) { }
    }

    /** 当前任务是从哪个 alias 进来的（app.rewind.tm.LaunchOlive → "Olive"）。 */
    private static String launchingAlias(Context c) {
        try {
            if (!(c instanceof android.app.Activity)) return "";
            android.content.Intent it = ((android.app.Activity) c).getIntent();
            if (it == null || it.getComponent() == null) return "";
            String full = it.getComponent().getClassName();
            int dot = full.lastIndexOf('.');
            String simple = dot >= 0 ? full.substring(dot + 1) : full;
            return simple.startsWith("Launch") ? simple.substring(6) : "";
        } catch (Throwable t) { return ""; }
    }

    private static ComponentName cn(String pkg, String cap) {
        return new ComponentName(pkg, pkg + ".Launch" + cap);
    }
}

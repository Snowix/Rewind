package app.rewind.tm;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The recorder: frame-by-frame text snapshots plus clipboard capture.
 * Only text carried by the event itself is used — no window-tree traversal.
 */
public class StenographerService extends AccessibilityService {
    private static final String TAG = "RewindService";
    public static final String ACTION_RECORDS_CHANGED = "app.rewind.tm.RECORDS_CHANGED";
    /** 本次变化涉及的数据项目，逗号分隔；空表示全部（由设备分项开关再过滤）。 */
    public static final String EXTRA_CATS = "cats";
    private static final int MAX_SNAPSHOTS = 240;
    /* 长文本界面里，每次 TYPE_VIEW_TEXT_CHANGED 都带整段正文。240 帧 ×
       上万字会把几十 MB 字符串一直留在堆里，GC 一频繁输入就卡。这里同时用
       「单会话字符预算 + 连续输入节流 + 会话超时」三层把上界钉死。 */
    private static final long MAX_SNAPSHOT_CHARS = 96_000L;
    /** 会话最长 30 分钟：超时落库并重开，避免一直停在同一页无限累积。 */
    private static final long SESSION_MAX_MS = 30L * 60L * 1000L;
    /** 只对超过 2000 字的正文启用帧节流；短文本仍保留完整逐帧回放。 */
    private static final int LONG_TEXT_LIMIT = 2000;
    private static final long LONG_TEXT_FRAME_MS = 140L;

    private String mPkg, mFocusKey, mLastText;
    /* 应用触发 —— 记录上一次的前台应用与页面（Activity） */
    private static String sLastAppPkg = "", sLastAppCls = "";
    private String mHomePkg;
    private final List<String> mSnapshots = new ArrayList<>();
    private long mSnapshotChars;
    private long mStartTs, mLastTs, mBroadcastAt;
    private final Handler mTickHandler = new Handler(Looper.getMainLooper());
    /** 补读页回环屏蔽的看门狗定时器（与 mTick 分开，避免被 flush 逻辑干扰）。 */
    private final Handler mClipHandler = new Handler(Looper.getMainLooper());
    /* R275：剪贴板采集 —— 复制发生时落库到剪切板页，不再 2 秒轮询 */
    private ClipboardManager mClipboard;
    private ClipboardManager.OnPrimaryClipChangedListener mClipListener;
    private final Runnable mTick = new Runnable() {
        @Override public void run() {
            try {
                /* 设置页的「连续编辑合并」等采集参数由 WebView 写入，
                   定时重载一次，保证修改后立即生效，不必重启无障碍服务。 */
                try { Prefs.reload(StenographerService.this); } catch (Throwable ignored) { }
                /* 打字停顿即落库：以前必须切换焦点才 flush，导致后台看起来不记录 */
                flushIfIdle();
                /* 删除这里每 2 秒一次的系统剪切板读取。
                   Android 10+ 后台读到的多半是空值，却会产生每分钟 30 次无意义访问；
                   真正的复制改由 OnPrimaryClipChangedListener 驱动。 */
            } catch (Throwable ignored) { }
            mTickHandler.postDelayed(this, 2000L);
        }
    };

    private static volatile StenographerService sInstance;
    private static volatile String sForegroundPkg = "";
    private static volatile long sForegroundAt;
    /** 补读页正在前台读取 —— 期间屏蔽新的变更回调，切断「读→焦点→回调→读」回环。 */
    private static volatile boolean sCapturing;

    /** 只返回 10 分钟内识别到的「有效前台应用」，系统界面/悬浮层不会覆盖它。 */
    public static String foregroundPackage() {
        String p = sForegroundPkg;
        if (p == null || p.isEmpty()) return "";
        if (System.currentTimeMillis() - sForegroundAt > 10L * 60L * 1000L) return "";
        return p;
    }
    public static long foregroundAt() { return sForegroundAt; }
    public static boolean serviceAlive() { return sInstance != null; }

    /** 当前前台应用包名 / 页面类名（自动化「获取当前应用」用）。 */
    public static String currentApp() { return sLastAppPkg == null ? "" : sLastAppPkg; }
    public static String currentAct() { return sLastAppCls == null ? "" : sLastAppCls; }

    /** 执行一个全局动作（返回 / 主页 / 通知栏 / 锁屏），由无障碍服务完成。 */
    public static boolean globalAction(int action) {
        StenographerService svc = sInstance;
        if (svc == null) return false;
        try { return svc.performGlobalAction(action); }
        catch (Throwable t) { Log.w(TAG, "global action: " + t); return false; }
    }

    /** 收起通知栏 / 控制中心，避免它们成为活动窗口干扰账号填充。 */
    public static void dismissShade(Context c) {
        StenographerService svc = sInstance;
        if (svc != null) {
            try { svc.performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE); }
            catch (Throwable t) { Log.w(TAG, "dismiss shade: " + t); }
        }
        try { c.sendBroadcast(new Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)); }
        catch (Throwable ignored) { }
    }

    /** 本应用是否有 Activity 处于前台 —— 只有前台读剪切板才不会被系统拒绝。 */
    private boolean mForeground;

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        Store.get(this);
        Prefs.reload(this);
        /* R275：注册剪贴板变化监听，复制即入库 */
        try {
            mClipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (mClipboard != null) {
                mClipListener = () -> {
                    try { onClipboardChanged(this); } catch (Throwable ignored) { }
                };
                mClipboard.addPrimaryClipChangedListener(mClipListener);
                DiagLog.i(this, "Clip", "listener registered");
            }
            /* 授权了 Shizuku 就额外在 shell 进程注册一份系统监听：
               Android 10+ 后台普通应用读剪贴板会被拒，shell 身份不受这个限制。 */
            ClipboardShizuku.start(this);
        } catch (Throwable ignored) { }
        /* 用 Activity 生命周期精确跟踪前台状态，替代「先读失败再补读」的回环。 */
        try {
            getApplication().registerActivityLifecycleCallbacks(
                    new android.app.Application.ActivityLifecycleCallbacks() {
                        private int mResumed;
                        @Override public void onActivityCreated(android.app.Activity a, android.os.Bundle b) { }
                        @Override public void onActivityStarted(android.app.Activity a) { }
                        @Override public void onActivityResumed(android.app.Activity a) {
                            mResumed++; mForeground = true;
                        }
                        @Override public void onActivityPaused(android.app.Activity a) {
                            mResumed = Math.max(0, mResumed - 1);
                            mForeground = mResumed > 0;
                        }
                        @Override public void onActivityStopped(android.app.Activity a) { }
                        @Override public void onActivitySaveInstanceState(android.app.Activity a, android.os.Bundle b) { }
                        @Override public void onActivityDestroyed(android.app.Activity a) { }
                    });
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        Prefs.reload(this);
        CleanupScheduler.schedule(this);
        AccessibilityServiceInfo info = getServiceInfo();
        if (info != null) {
            info.eventTypes = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_FOCUSED
                    | AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    | AccessibilityEvent.TYPE_VIEW_CLICKED
                    | AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED;
            info.notificationTimeout = 80L;
            /* 允许枚举所有交互窗口，才能跳过系统通知栏与其它悬浮层 */
            info.flags |= AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
            setServiceInfo(info);
        }
        mTickHandler.removeCallbacks(mTick);
        mTickHandler.postDelayed(mTick, 2000L);
        DiagLog.i(this, "Service", "accessibility service connected");
    }










    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        /* 前台应用识别：排除系统界面、输入法与其它悬浮层。
           通知栏、控制中心、清理软件的浮窗事件包名是 SystemUI/launcher，
           旧逻辑会把它们当成「当前应用」，导致填充提示识别到系统界面。 */
        CharSequence fp = event.getPackageName();
        if (fp != null) {
            String p = fp.toString();
            if (!getPackageName().equals(p) && isUserApp(p)) {
                sForegroundPkg = p;
                sForegroundAt = System.currentTimeMillis();
            }
        }
        int type = event.getEventType();
        /* 应用打开 / 关闭 / 页面打开 —— 只在窗口状态变化时判断，
           自己切到桌面算上一个应用关闭；SystemUI 之类的浮层不参与，避免误判。 */
        if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            try {
                CharSequence pcs2 = event.getPackageName();
                CharSequence ccs2 = event.getClassName();
                String p2 = pcs2 == null ? "" : pcs2.toString();
                String c2 = ccs2 == null ? "" : ccs2.toString();
                if (getPackageName().equals(p2)) {
                    /* 本软件自己的页面不算应用切换 */
                } else if (isUserApp(p2)) {
                    if (!p2.equals(sLastAppPkg)) {
                        sLastAppPkg = p2;
                        sLastAppCls = c2;
                    } else if (!c2.equals(sLastAppCls)) {
                        sLastAppCls = c2;
                    }
                } else if (!p2.isEmpty() && p2.equals(homePkg())) {
                    sLastAppPkg = "";
                    sLastAppCls = "";
                }
            } catch (Throwable ignored) { }
        }
        /* 点击 / 窗口内容变化不再顺手读剪切板。 */
        if (type == AccessibilityEvent.TYPE_VIEW_FOCUSED) {
            CharSequence p = event.getPackageName();
            String key = p == null ? "" : p.toString() + "#" + event.getClassName();
            if (mFocusKey != null && !mFocusKey.equals(key)) flush();
            mFocusKey = key;
            return;
        }
        if (type != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return;
        try {
            if (!Prefs.enabled(this)) { if (!mSnapshots.isEmpty()) flush(); return; }
            CharSequence pkgCs = event.getPackageName();
            if (pkgCs == null) return;
            String pkg = pkgCs.toString();
            if (getPackageName().equals(pkg)) return;
            if (!allowed(pkg)) { if (pkg.equals(mPkg)) drop(); return; }
            if (Prefs.ignorePassword() && (event.isPassword() || looksLikeOtp(event))) {
                if (pkg.equals(mPkg)) drop();
                return;
            }
            List<CharSequence> texts = event.getText();
            String current = texts != null && !texts.isEmpty() ? String.valueOf(texts.get(0)) : "";
            CharSequence before = event.getBeforeText();
            String prev = before == null ? "" : before.toString();
            /* getEventTime() 是 uptimeMillis，不是挂钟时间；必须用当前时间。 */
            long now = System.currentTimeMillis();

            int merge = Prefs.mergeWindowMs();
            /* 同一应用内只要没有切换应用，就始终归并为一条记录。
               不再因为「打字停顿超过合并窗口」另起一条，避免写作过程中
               被拆成几十条、把时光轴灌满。只有切换应用（或用户把合并窗口
               设为 0 表示不合并）才开启新会话。 */
            boolean newSession = !pkg.equals(mPkg) || merge <= 0;
            if (newSession) {
                flush();
                mPkg = pkg; mStartTs = now; mSnapshots.clear(); mSnapshotChars = 0;
                if (!prev.isEmpty()) { mSnapshots.add(prev); mSnapshotChars = prev.length(); }
                mLastText = prev;
            }
            if (Prefs.dedupe() && current.equals(mLastText)) { mLastTs = now; return; }
            /* 长文本连续打字时，140ms 内的变化只更新末帧，不再每敲一个键
               就把整段正文复制一份；最终文本仍由末帧给出，不影响落库内容。 */
            if (!mSnapshots.isEmpty() && current.length() >= LONG_TEXT_LIMIT
                    && now - mLastTs < LONG_TEXT_FRAME_MS) {
                int last = mSnapshots.size() - 1;
                mSnapshotChars -= mSnapshots.get(last).length();
                mSnapshots.set(last, current);
                mSnapshotChars += current.length();
                mLastText = current;
                mLastTs = now;
                if (mSnapshotChars > MAX_SNAPSHOT_CHARS) compactSnapshots();
                return;
            }
            /* 帧数或字符预算任一触顶就抽稀，长文本会话不再无限增长。 */
            if (mSnapshots.size() >= MAX_SNAPSHOTS
                    || mSnapshotChars + current.length() > MAX_SNAPSHOT_CHARS) compactSnapshots();
            mSnapshots.add(current);
            mSnapshotChars += current.length();
            mLastText = current;
            mLastTs = now;
        } catch (Throwable t) {
            Log.w(TAG, "event ignored: " + t);
        }
    }

    /** 只有「有启动图标的第三方/可启动应用」才算当前应用。 */
    /** 桌面包名（用于判断「应用被关掉退到桌面」）。 */
    private String homePkg() {
        if (mHomePkg != null) return mHomePkg;
        try {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = getPackageManager()
                    .resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            mHomePkg = ri == null || ri.activityInfo == null ? "" : ri.activityInfo.packageName;
        } catch (Throwable e) { mHomePkg = ""; }
        return mHomePkg;
    }

    private boolean isUserApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        String p = pkg.toLowerCase(Locale.ROOT);
        if (p.equals("android") || p.startsWith("com.android.systemui")
                || p.startsWith("com.android.settings") || p.startsWith("com.android.launcher")
                || p.contains("systemui") || p.contains("inputmethod") || p.endsWith(".ime")
                || p.contains("floating") || p.contains("floatball")
                || p.startsWith("com.miui.securitycenter")
                || p.startsWith("com.huawei.systemmanager")
                || p.startsWith("com.coloros.safecenter")
                || p.startsWith("com.vivo.permissionmanager")) return false;
        try { return getPackageManager().getLaunchIntentForPackage(pkg) != null; }
        catch (Throwable t) { return false; }
    }

    private boolean allowed(String pkg) {
        String id = AppCatalog.idFor(pkg);
        if (Prefs.ignoredApps().contains(pkg) || Prefs.ignoredApps().contains(id)) return false;
        if ("whitelist".equals(Prefs.scope())) {
            Set<String> wl = Prefs.whitelist();
            return wl.contains(pkg) || wl.contains(id);
        }
        return true;
    }

    private boolean looksLikeOtp(AccessibilityEvent e) {
        List<CharSequence> t = e.getText();
        if (t == null || t.isEmpty()) return false;
        return String.valueOf(t.get(0)).trim().matches("\\d{4,8}");
    }

    private void drop() {
        mPkg = null; mSnapshots.clear(); mSnapshotChars = 0;
        mLastText = null; mLastTs = 0;
    }

    private synchronized void flush() {
        if (mPkg == null || mSnapshots.isEmpty()) {
            mPkg = null; mSnapshots.clear(); mSnapshotChars = 0; return;
        }
        String pkg = mPkg;
        List<String> copy = new ArrayList<>(mSnapshots);
        long start = mStartTs > 0 ? mStartTs : System.currentTimeMillis();
        long end = Math.max(mLastTs, start);
        mPkg = null; mSnapshots.clear(); mSnapshotChars = 0; mLastText = null;

        String text = copy.get(copy.size() - 1);
        if (text == null || text.length() < Prefs.minLength()) return;
        for (String w : Prefs.sensitiveWords()) {
            if (!TextUtils.isEmpty(w) && text.contains(w)) return;
        }
        if (Prefs.dedupe() && text.equals(Store.get(this).lastText(pkg))) return;

        long id = Store.get(this).insert(this, pkg, copy, start, end, Store.SOURCE_CAPTURE);
        if (id < 0) return;
        Store.get(this).enforceMaxCats(this);
        broadcast();
    }

    private void broadcast() {
        long now = System.currentTimeMillis();
        if (now - mBroadcastAt < 400L) return;
        mBroadcastAt = now;
        sendBroadcast(new Intent(ACTION_RECORDS_CHANGED)
                .putExtra(EXTRA_CATS, "timeline,starred").setPackage(getPackageName()));
    }

    /** 定时检查会话上限：长时间停在长文本界面也会定期落库重开，释放逐帧快照。 */
    private synchronized void flushIfIdle() {
        /* 上限从 6 小时收紧到 30 分钟。原来是「同一应用内永不拆条」，
           结果用户写长文时整段正文的每一帧都会一直堆在内存里；现在超时落库
           后重开会话，内存回到单帧，输入不再被 GC 拖卡。 */
        if (mPkg != null && !mSnapshots.isEmpty()
                && System.currentTimeMillis() - mStartTs >= SESSION_MAX_MS) flush();
    }

    /** 快照抽稀：保留首帧与末帧，其余按步长采样；长文本时加大步长直到落回预算内。 */
    private void compactSnapshots() {
        int n = mSnapshots.size();
        if (n < 8) return;
        List<String> kept = new ArrayList<>();
        long chars = 0;
        int stride = 2;
        do {
            kept.clear();
            chars = 0;
            for (int i = 0; i < n; i++) {
                if (i == 0 || i == n - 1 || i % stride == 0) {
                    String s = mSnapshots.get(i);
                    kept.add(s);
                    chars += s.length();
                }
            }
            stride *= 2;
        } while (chars > MAX_SNAPSHOT_CHARS * 3 / 4 && stride <= 64);
        mSnapshots.clear();
        mSnapshots.addAll(kept);
        mSnapshotChars = chars;
    }

    /* ------------------------- 无障碍截图（供藏影阁使用） ------------------------- */

    public interface ShotCallback { void onShot(Bitmap bmp, String msg); }

    /** Android 11+ 可用无障碍 takeScreenshot，无需 MediaProjection 授权。 */
    public static void takeScreenshot(Context c, final ShotCallback cb) {
        final StenographerService svc = sInstance;
        if (svc == null) { cb.onShot(null, "请先开启无障碍服务"); return; }
        if (android.os.Build.VERSION.SDK_INT < 30) {
            cb.onShot(null, "系统版本低于 Android 11，暂不支持直接截图");
            return;
        }
        /* 系统对无障碍截图有最短间隔限制（约 300ms），取色器跟着准星连续取值时
           会撞上这个限制，回调错误码 3。这里统一排队，间隔不够就推迟到够为止 ——
           比在调用方各自去抖更可靠，截图工具也一并受益。 */
        long now = android.os.SystemClock.uptimeMillis();
        long wait = sShotAt + SHOT_GAP_MS - now;
        if (wait > 0) {
            sShotAt = now + wait;
            new Handler(Looper.getMainLooper()).postDelayed(() -> shootNow(svc, cb), wait);
        } else {
            sShotAt = now;
            shootNow(svc, cb);
        }
    }

    private static volatile long sShotAt = 0L;
    private static final long SHOT_GAP_MS = 360L;

    private static void shootNow(StenographerService svc, final ShotCallback cb) {
        try {
            svc.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, svc.getMainExecutor(),
                    new TakeScreenshotCallback() {
                        @Override public void onSuccess(ScreenshotResult r) {
                            Bitmap soft = null;
                            try {
                                Bitmap hb = Bitmap.wrapHardwareBuffer(
                                        r.getHardwareBuffer(), r.getColorSpace());
                                if (hb != null) soft = hb.copy(Bitmap.Config.ARGB_8888, false);
                            } catch (Throwable ignored) { }
                            cb.onShot(soft, soft == null ? "截图解码失败" : "ok");
                        }
                        @Override public void onFailure(int errorCode) {
                            cb.onShot(null, "截图失败（错误码 " + errorCode + "）");
                        }
                    });
        } catch (Throwable t) {
            cb.onShot(null, "截图不可用：" + t.getMessage());
        }
    }

    /** 传送门远程控制：仅在对方明确授权后，通过无障碍执行系统级指令。 */
    /* ------------------------------------------------- 自动确认截屏授权 */



    public static boolean performRemote(String cmd) {
        StenographerService svc = sInstance;
        if (svc == null || cmd == null) return false;
        try {
            switch (cmd) {
                case "back": return svc.performGlobalAction(GLOBAL_ACTION_BACK);
                case "home": return svc.performGlobalAction(GLOBAL_ACTION_HOME);
                case "recents": return svc.performGlobalAction(GLOBAL_ACTION_RECENTS);
                case "lock":
                    return android.os.Build.VERSION.SDK_INT >= 28
                            && svc.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
                default: return false;
            }
        } catch (Throwable t) { return false; }
    }

    /** 回到应用时立即把尚未落库的输入快照写入数据库。 */
    public static void flushNow() {
        StenographerService svc = sInstance;
        if (svc != null) { try { svc.flush(); } catch (Throwable ignored) { } }
    }

    @Override public void onInterrupt() { flush(); DiagLog.w(this, "Service", "interrupted"); }

    @Override public boolean onUnbind(Intent intent) { flush(); return super.onUnbind(intent); }
    @Override public void onDestroy() {
        try {
            if (mClipboard != null && mClipListener != null)
                mClipboard.removePrimaryClipChangedListener(mClipListener);
        } catch (Throwable ignored) { }
        mTickHandler.removeCallbacks(mTick);
        flush();
        DiagLog.w(this, "Service", "accessibility service destroyed");
        sInstance = null;
        super.onDestroy();
    }

    /** 剪贴板出现真实变化的统一入口。
     *  Shizuku shell 服务可用时优先从 shell 进程读；不可用或这一次读失败，
     *  仍回落到本进程直读 —— 后者在后台可能被系统拒绝，但失败只是返回 false，
     *  不能因为「shell 在但读失败」就整条放弃（ROM 差异下会一条都记不到）。 */
    static void onClipboardChanged(Context c) {
        ClipboardShizuku.start(c);
        boolean shellOk = ClipboardShizuku.available();
        if (shellOk) {
            String shellText = ClipboardShizuku.read();
            if (shellText != null) {
                DiagLog.i(c, "Clip", "shell read len=" + shellText.length());
                storeClipText(c, shellText);
                return;
            }
            /* 读空了（剪贴板正被别的应用写 / 刚连上还没就绪 / shell 侧被 ROM 拦），
               落到下面的直读；直读也失败再按 shell 重试。 */
            DiagLog.w(c, "Clip", "shell read failed, fallback to direct");
        }
        /* 不再用「前台标记」当闸门：无障碍服务可能比 Activity 先启动或后重启，
           那个标记会长期停在 false，前台复制也会被误判成后台。 */
        boolean direct = readClipboardNow(c);
        DiagLog.i(c, "Clip", "direct read=" + direct + " shell=" + shellOk);
        if (direct) return;
        if (shizukuGranted()) retryShellRead(c, 4);
    }

    /** 剪贴板补读重试 —— 只保留最新一次复制的那组重试，避免多次复制互相覆盖。 */
    private static final Handler sClipRetry = new Handler(Looper.getMainLooper());
    private static int sRetrySeq;

    private static boolean shizukuGranted() {
        try { return ShizukuShell.granted(); } catch (Throwable t) { return false; }
    }

    private static void retryShellRead(Context c, int times) {
        final Context app = c.getApplicationContext();
        final int seq = ++sRetrySeq;
        for (int i = 0; i < times; i++) {
            final long delay = 200L * (1L << i);   /* 200 / 400 / 800 / 1600ms */
            sClipRetry.postDelayed(() -> {
                if (seq != sRetrySeq) return;      /* 期间又复制了新的，放弃这一轮 */
                try {
                    ClipboardShizuku.start(app);
                    if (!ClipboardShizuku.available()) return;
                    String t = ClipboardShizuku.read();
                    if (t != null && !t.equals(Prefs.lastClip(app))) {
                        sRetrySeq++;               /* 读到了，后面的重试作废 */
                        storeClipText(app, t);
                    }
                } catch (Throwable ignored) { }
            }, delay);
        }
    }

    /** Shizuku UserService 里的系统监听回调（后台线程）。 */
    public static void onShellClipChanged() {
        Context c = sInstance;
        if (c == null) c = ClipboardShizuku.appContext();
        if (c == null) return;
        String text = ClipboardShizuku.read();
        if (text == null) { readClipboardNow(c); return; }
        storeClipText(c, text);
    }

    /** R275：读取当前系统剪贴板并入库（剪切板页用） */
    public static void captureClipboardNow(Context c) {
        /* shell 链路在时从 shell 进程读，避免后台被系统拒绝的无效访问。 */
        if (ClipboardShizuku.available()) {
            String text = ClipboardShizuku.read();
            if (text != null) {
                DiagLog.i(c, "Clip", "manual shell read len=" + text.length());
                storeClipText(c, text);
                return;
            }
        }
        boolean ok = readClipboardNow(c);
        DiagLog.i(c, "Clip", "manual direct read=" + ok);
    }

    private static boolean readClipboardNow(Context c) {
        try {
            if (c == null) return false;
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return false;
            ClipData cd = cm.getPrimaryClip();
            if (cd == null || cd.getItemCount() == 0) return false;
            /* 剪切板里是图片时交给 SyncClipboard 按 Image 同步，不当成 content:// 文本入库。 */
            try {
                ClipData.Item item = cd.getItemAt(0);
                android.net.Uri u = item.getUri();
                if (u != null) {
                    String mime = cd.getDescription() == null ? null : cd.getDescription().getMimeType(0);
                    String real = null;
                    try { real = c.getContentResolver().getType(u); } catch (Throwable ignored) { }
                    String m = (mime != null && !mime.isEmpty()) ? mime : real;
                    if (m != null && m.startsWith("image/")) {
                        SyncClipboard.onLocalImage(c, u.toString());
                        return true;
                    }
                }
            } catch (Throwable ignored) { }
            CharSequence cs = cd.getItemAt(0).coerceToText(c);
            if (cs == null || cs.length() == 0) return false;
            storeClipText(c, cs.toString().trim());
            return true;
        } catch (Throwable ignored) { return false; }
    }

    /** R275：文字剪切板去重用 Prefs.lastClip + Store.addClip 入库 */
    static void storeClipText(Context c, String text) {
        if (c == null || text == null) return;
        text = text.trim();
        if (text.length() < 2 || text.equals(Prefs.lastClip(c))) {
            DiagLog.i(c, "Clip", "skip len=" + text.length()
                    + (text.equals(Prefs.lastClip(c)) ? " (same as lastClip)" : " (too short)"));
            return;
        }
        Prefs.setLastClip(c, text);
        /* 本机新复制的文字推给 SyncClipboard；远端下载先写 lastClip，不会回到这里。 */
        try {
            if (Prefs.clipHistorySync()) SyncClipboard.onLocalClip(c, text);
            else SyncClipboard.markPending(c, text);
        } catch (Throwable ignored) { }
        try {
            Store.get(c).addClip(text, System.currentTimeMillis());
            DiagLog.i(c, "Clip", "stored len=" + text.length());
        } catch (Throwable t) {
            DiagLog.w(c, "Clip", "store failed: " + t);
        }
        try {
            c.sendBroadcast(new Intent(ACTION_RECORDS_CHANGED)
                    .putExtra(EXTRA_CATS, "clipboard").setPackage(c.getPackageName()));
        } catch (Throwable ignored) { }
    }

    /** 账号填充：只遍历 TYPE_APPLICATION 窗口，跳过通知栏与其它悬浮层；
     *  用 ACTION_SET_TEXT 写入账号与密码，绝不经过剪切板。 */
    public static int fillFocused(String account, String secret) {
        StenographerService svc = sInstance;
        if (svc == null) return 0;
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> wins = svc.getWindows();
            for (AccessibilityWindowInfo w : wins) {
                if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w.getRoot();
                if (r != null) roots.add(r);
            }
        } catch (Throwable t) { Log.w(TAG, "windows: " + t); }
        if (roots.isEmpty()) {
            try {
                AccessibilityNodeInfo r = svc.getRootInActiveWindow();
                if (r != null) roots.add(r);
            } catch (Throwable ignored) { }
        }
        try {
            List<AccessibilityNodeInfo> edits = new ArrayList<>();
            for (AccessibilityNodeInfo root : roots) collectEditable(root, edits, 0);
            if (edits.isEmpty()) return 0;

            AccessibilityNodeInfo pwd = null, acc = null;
            for (AccessibilityNodeInfo e : edits) {
                if (isPasswordField(e)) { if (pwd == null) pwd = e; }
                else if (acc == null) acc = e;
            }
            for (AccessibilityNodeInfo e : edits) {
                if (e.isFocused() && !isPasswordField(e)) { acc = e; break; }
            }
            if (acc == null) acc = firstOther(edits, pwd);
            if (pwd == null) pwd = firstOther(edits, acc);

            int n = 0;
            if (acc != null && account != null && !account.isEmpty()
                    && setNodeText(acc, account)) n++;
            if (pwd != null && pwd != acc && secret != null && !secret.isEmpty()
                    && setNodeText(pwd, secret)) n++;
            if (n == 0 && !edits.isEmpty()
                    && setNodeText(edits.get(0), account == null ? "" : account)) n = 1;
            return n;
        } catch (Throwable t) { Log.w(TAG, "fill: " + t); return 0; }
        finally {
            for (AccessibilityNodeInfo r : roots) {
                try { r.recycle(); } catch (Throwable ignored) { }
            }
        }
    }

    private static AccessibilityNodeInfo firstOther(List<AccessibilityNodeInfo> list,
                                                    AccessibilityNodeInfo skip) {
        for (AccessibilityNodeInfo n : list) if (n != skip) return n;
        return null;
    }

    /* ------------------ 自动化用的两个无障碍能力 ------------------ */

    /** 把文字写进当前焦点输入框。返回实际写入的控件数（0 = 找不到可写的输入框）。 */
    public static int inputToFocus(String text) {
        StenographerService svc = sInstance;
        if (svc == null) return 0;
        List<AccessibilityNodeInfo> roots = appRoots(svc);
        if (roots.isEmpty()) return 0;
        int n = 0;
        try {
            AccessibilityNodeInfo target = null;
            List<AccessibilityNodeInfo> edits = new ArrayList<>();
            for (AccessibilityNodeInfo root : roots) collectEditable(root, edits, 0);
            for (AccessibilityNodeInfo e : edits) {
                if (e.isFocused()) { target = e; break; }
            }
            if (target == null && !edits.isEmpty()) target = edits.get(0);
            if (target != null) {
                try { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS); } catch (Throwable ignored) { }
                if (setNodeText(target, text)) n = 1;
            }
        } catch (Throwable t) { Log.w(TAG, "inputToFocus: " + t); }
        finally { recycleAll(roots); }
        return n;
    }

    /** 按控件 ID（viewIdResourceName 的一部分）点击。vid 为空时退化成按文字点。 */
    public static int clickById(String vid, String fallbackText) {
        StenographerService svc = sInstance;
        if (svc == null || vid == null || vid.trim().isEmpty()) return 0;
        final String w = vid.trim();
        List<AccessibilityNodeInfo> roots = appRoots(svc);
        if (roots.isEmpty()) return 0;
        int hits = 0;
        try {
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            for (AccessibilityNodeInfo root : roots) collectAll(root, all, 0);
            for (AccessibilityNodeInfo n : all) {
                String idn = "";
                try { idn = n.getViewIdResourceName(); } catch (Throwable ignored) { }
                if (idn == null || idn.isEmpty()) continue;
                if (!idn.equals(w) && !idn.endsWith(":id/" + w) && !idn.contains(w)) continue;
                if (fallbackText != null && !fallbackText.trim().isEmpty()) {
                    String lb = nodeLabel(n);
                    if (!lb.contains(fallbackText.trim())) continue;
                }
                if (clickNode(n)) { hits++; break; }
            }
        } catch (Throwable t) { Log.w(TAG, "clickById: " + t); }
        finally { recycleAll(roots); }
        return hits;
    }

    /** 按屏幕坐标点击（无障碍手势，API 24+）。坐标是屏幕像素。 */
    public static boolean clickAt(Context c, int x, int y) {
        StenographerService svc = sInstance;
        if (svc == null || x < 0 || y < 0) return false;
        try {
            if (Build.VERSION.SDK_INT < 24) return false;
            android.graphics.Path p = new android.graphics.Path();
            p.moveTo(x, y);
            android.accessibilityservice.GestureDescription.Builder b =
                    new android.accessibilityservice.GestureDescription.Builder()
                            .addStroke(new android.accessibilityservice.GestureDescription
                                    .StrokeDescription(p, 0, 60));
            return svc.dispatchGesture(b.build(), null, null);
        } catch (Throwable t) {
            Log.w(TAG, "clickAt: " + t);
            return false;
        }
    }

    /** 按文字点击控件。mode: exact / has / regex。返回点中的控件数。 */    public static int clickByText(String want, String mode) {
        StenographerService svc = sInstance;
        if (svc == null || want == null || want.trim().isEmpty()) return 0;
        final String w = want.trim();
        final boolean has = "has".equals(mode) || "contains".equals(mode);
        final java.util.regex.Pattern re;
        if ("regex".equals(mode)) {
            try { re = java.util.regex.Pattern.compile(w, java.util.regex.Pattern.CASE_INSENSITIVE); }
            catch (Throwable t) { return 0; }
        } else re = null;
        List<AccessibilityNodeInfo> roots = appRoots(svc);
        if (roots.isEmpty()) return 0;
        int hits = 0;
        try {
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            for (AccessibilityNodeInfo root : roots) collectAll(root, all, 0);
            for (AccessibilityNodeInfo n : all) {
                String label = nodeLabel(n);
                if (label.isEmpty()) continue;
                boolean ok;
                if (re != null) ok = re.matcher(label).find();
                else if (has) ok = label.contains(w);
                else ok = label.equals(w);
                if (!ok) continue;
                if (clickNode(n)) { hits++; break; }
            }
        } catch (Throwable t) { Log.w(TAG, "clickByText: " + t); }
        finally { recycleAll(roots); }
        return hits;
    }

    /**
     * 把当前界面上的可见文字拼成一段（上限 4000 字）。
     * 浏览器填充靠它判断「这个页面是哪个站点」—— 页面顶部可能显示站点名，也可能显示网址。
     */
    public static String screenText() {
        StenographerService svc = sInstance;
        if (svc == null) return "";
        StringBuilder sb = new StringBuilder();
        List<AccessibilityNodeInfo> roots = appRoots(svc);
        try {
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            for (AccessibilityNodeInfo r : roots) collectAll(r, all, 0);
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (AccessibilityNodeInfo n : all) {
                String t = nodeLabel(n);
                if (t == null || t.isEmpty() || !seen.add(t)) continue;
                sb.append(t).append('\n');
                if (sb.length() >= 4000) break;
            }
        } catch (Throwable t) { Log.w(TAG, "screenText: " + t); }
        finally { recycleAll(roots); }
        return sb.toString();
    }

    /**
     * 工具箱 —— 取屏幕坐标 (x,y) 处「最具体」的节点信息。
     * 只在节点自身有文字 / contentDescription / viewId 时才算命中，取包围面积最小的那个，
     * 这样点到列表项里的一行文字时拿到的是那一行，而不是整张卡片。
     */
    public static String probeAt(int x, int y) { return probeAt(x, y, false); }

    /** 只要文字层（准星压着图片但下面还有字时，翻译 / 取文字优先拿字）。 */
    public static String probeTextAt(int x, int y) { return probeAt(x, y, true); }

    private static String probeAt(int x, int y, boolean preferText) {
        org.json.JSONObject out = new org.json.JSONObject();
        StenographerService svc = sInstance;
        try {
            out.put("ok", false);
            if (svc == null) { out.put("msg", "请先开启无障碍服务"); return out.toString(); }
            List<AccessibilityNodeInfo> roots = appRoots(svc);
            List<AccessibilityNodeInfo> all = new ArrayList<>();
            for (AccessibilityNodeInfo r : roots) collectAll(r, all, 0);
            Rect best = null, bb = new Rect();
            String bText = "", bId = "", bCls = "";
            Rect bestText = null;
            String tText = "", tId = "", tCls = "";
            try {
                for (AccessibilityNodeInfo n : all) {
                    bb.setEmpty();
                    n.getBoundsInScreen(bb);
                    if (bb.isEmpty() || !bb.contains(x, y)) continue;
                    String t = nodeLabel(n);
                    String id = n.getViewIdResourceName();
                    CharSequence cn = n.getClassName();
                    String cls = cn == null ? "" : cn.toString();
                    /* 框要贴到「真正有内容的那一层」——
                       纯容器（LinearLayout / FrameLayout / RecyclerView…）不算内容，
                       跳过它们才能框住文字、图片、按钮本身，而不是整块背景。
                       空文字但有内容的图片 / 输入框 / 文本控件仍然算。 */
                    if (t.isEmpty() && (id == null || id.isEmpty()) && !isContentClass(cls)) continue;
                    long area = (long) bb.width() * bb.height();
                    if (!t.isEmpty()
                            && (bestText == null
                            || area < (long) bestText.width() * bestText.height())) {
                        bestText = new Rect(bb);
                        tText = t; tId = id == null ? "" : id; tCls = cls;
                    }
                    if (best != null && area >= (long) best.width() * best.height()) continue;
                    best = new Rect(bb);
                    bText = t; bId = id == null ? "" : id; bCls = cls;
                }
            } finally {
                recycleAll(all);
                recycleAll(roots);
            }
            if (preferText && bestText != null) {
                best = bestText; bText = tText; bId = tId; bCls = tCls;
            }
            if (best == null) { out.put("msg", "这里没有可识别的控件"); return out.toString(); }
            boolean image = bText.isEmpty()
                    && bCls.toLowerCase(java.util.Locale.ROOT).contains("image");
            out.put("ok", true)
                    .put("text", bText)
                    .put("viewId", bId)
                    .put("cls", bCls)
                    .put("image", image)
                    .put("l", best.left).put("t", best.top)
                    .put("r", best.right).put("b", best.bottom);
        } catch (Throwable t) {
            try { out.put("ok", false).put("msg", "读取失败"); } catch (Throwable ignored) { }
        }
        return out.toString();
    }

    private static List<AccessibilityNodeInfo> appRoots(StenographerService svc) {
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        try {
            List<AccessibilityWindowInfo> wins = svc.getWindows();
            if (wins != null) for (AccessibilityWindowInfo w2 : wins) {
                if (w2 == null || w2.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                AccessibilityNodeInfo r = w2.getRoot();
                if (r != null) roots.add(r);
            }
        } catch (Throwable ignored) { }
        if (roots.isEmpty()) {
            try {
                AccessibilityNodeInfo r = svc.getRootInActiveWindow();
                if (r != null) roots.add(r);
            } catch (Throwable ignored) { }
        }
        return roots;
    }

    /**
     * 这一层算不算「内容」。
     * 只认文字 / 图片 / 按钮 / 输入框 / 开关这类真正有东西的控件；
     * 各种 Layout、RecyclerView、ScrollView、WebView 只是背景，框它们会框到一整块。
     */
    private static boolean isContentClass(String cls) {
        if (cls == null || cls.isEmpty()) return false;
        String c = cls.toLowerCase(java.util.Locale.ROOT);
        return c.contains("text") || c.contains("image") || c.contains("button")
                || c.contains("checkbox") || c.contains("radio") || c.contains("switch")
                || c.contains("seekbar") || c.contains("progressbar") || c.contains("tab")
                || c.contains("chip") || c.contains("label") || c.contains("icon");
    }

    private static void collectAll(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {        if (n == null || depth > 18 || out.size() >= 420) return;
        try {
            out.add(n);
            for (int i = 0; i < n.getChildCount(); i++) collectAll(n.getChild(i), out, depth + 1);
        } catch (Throwable ignored) { }
    }

    private static String nodeLabel(AccessibilityNodeInfo n) {
        try {
            CharSequence t = n.getText();
            if (t != null && t.length() > 0) return t.toString().trim();
            CharSequence d = n.getContentDescription();
            if (d != null && d.length() > 0) return d.toString().trim();
            CharSequence h = n.getHintText();
            if (h != null && h.length() > 0) return h.toString().trim();
        } catch (Throwable ignored) { }
        return "";
    }

    /** 点自己；点不动就往上找最近的可点祖先（TextView 通常在可点的 Row 里）。 */
    private static boolean clickNode(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 5 && cur != null; i++) {
            try {
                if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
                AccessibilityNodeInfo p = cur.getParent();
                if (p == null) break;
                cur = p;
            } catch (Throwable t) { break; }
        }
        return false;
    }

    private static void recycleAll(List<AccessibilityNodeInfo> list) {
        for (AccessibilityNodeInfo n : list) { try { n.recycle(); } catch (Throwable ignored) { } }
    }

    private static boolean isPasswordField(AccessibilityNodeInfo n) {
        try {
            if (n.isPassword()) return true;
            CharSequence hint = n.getHintText();
            if (hint != null && hint.toString().toLowerCase(Locale.ROOT).contains("password")) return true;
            if (hint != null && hint.toString().contains("密码")) return true;
            String id = n.getViewIdResourceName();
            if (id != null) {
                String l = id.toLowerCase(Locale.ROOT);
                if (l.contains("password") || l.contains("passwd") || l.contains("pwd")) return true;
            }
        } catch (Throwable ignored) { }
        return false;
    }

    private static boolean isEditable(AccessibilityNodeInfo n) {
        try { return n.isEditable() && n.isEnabled() && n.isVisibleToUser(); }
        catch (Throwable t) { return false; }
    }

    private static void collectEditable(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out, int depth) {
        if (n == null || depth > 14 || out.size() >= 32) return;
        try {
            if (isEditable(n)) out.add(n);
            for (int i = 0; i < n.getChildCount(); i++)
                collectEditable(n.getChild(i), out, depth + 1);
        } catch (Throwable ignored) { }
    }

    private static boolean setNodeText(AccessibilityNodeInfo n, String text) {
        try {
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    text == null ? "" : text);
            return n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        } catch (Throwable t) { return false; }
    }

    public static boolean isEnabled(Context c) {
        try {
            int on = Settings.Secure.getInt(c.getContentResolver(),
                    Settings.Secure.ACCESSIBILITY_ENABLED, 0);
            if (on == 0) return false;
            String raw = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (raw == null) return false;
            ComponentName me = new ComponentName(c, StenographerService.class);
            for (String part : raw.split(":")) {
                ComponentName cn = ComponentName.unflattenFromString(part);
                if (me.equals(cn) || (cn != null && me.getClassName().equals(cn.getClassName())
                        && me.getPackageName().equals(cn.getPackageName()))) return true;
            }
        } catch (Exception e) { Log.w(TAG, "service check: " + e); }
        return false;
    }
}

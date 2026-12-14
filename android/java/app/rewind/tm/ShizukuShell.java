package app.rewind.tm;

import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;

import java.io.InputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * R44：Shizuku 集成（官方 API，见 android/libs/shizuku-api.jar）。
 *
 * <p>链路：Shizuku 管理器把服务 binder 通过本应用声明的
 * {@code rikka.shizuku.ShizukuProvider}（authority {@code app.rewind.tm.shizuku}）推送进来，
 * 之后所有调用都经过 {@link rikka.shizuku.ShizukuBinderWrapper} 转发，
 * 由 {@code shizuku_server}（root / ADB 身份）代为执行 —— 因此本应用能拿到 shell 权限。</p>
 *
 * <p>注意：binder 是被「推」进来的，不是自己主动取的。装完本应用要先打开一次 Shizuku，
 * 让它扫到新的客户端，否则 {@link #alive()} 会一直 false。</p>
 */
public final class ShizukuShell {
    public static final String PKG = "moe.shizuku.privileged.api";
    private static final int REQ_CODE = 4401;

    private static volatile Boolean sPending;
    /** 授权回调里要报状态，只能自己留一份 application context。 */
    private static volatile Context sApp;
    private static final CountDownLatch RESULT = new CountDownLatch(1);
    /** R52：binder 是 Shizuku 主动「推」进来的。冷启动/服务端刚重启时它会晚到，
     *  用粘性监听记一下「最近一次收到过的时刻」，比反复 ping 更可靠。 */
    private static volatile long sBinderAt;
    private static volatile boolean sBinderHooked;
    /** 用户点了「拒绝且不再询问」：此时 requestPermission 不会再弹窗，只能去 Shizuku 里手动恢复。 */
    private static volatile boolean sDeniedForever;
    private static final rikka.shizuku.Shizuku.OnBinderReceivedListener BINDER_IN =
            new rikka.shizuku.Shizuku.OnBinderReceivedListener() {
                @Override public void onBinderReceived() {
                    sBinderAt = System.currentTimeMillis();
                    /* R61：冷启动时 binder 比无障碍服务晚到；这里第一时间绑定
                       shell 剪贴板服务，否则第一条真实复制仍会漏掉。 */
                    Context c = sApp;
                    if (c != null && granted()) ClipboardShizuku.start(c);
                }
            };
    private static final rikka.shizuku.Shizuku.OnBinderDeadListener BINDER_OUT =
            new rikka.shizuku.Shizuku.OnBinderDeadListener() {
                @Override public void onBinderDead() {
                    sBinderAt = 0L;
                }
            };
    private static final rikka.shizuku.Shizuku.OnRequestPermissionResultListener LISTENER =
            new rikka.shizuku.Shizuku.OnRequestPermissionResultListener() {
                @Override public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode != REQ_CODE) return;
                    boolean ok = grantResult == PackageManager.PERMISSION_GRANTED;
                    sPending = ok;
                    try { RESULT.countDown(); } catch (Throwable ignored) { }
                    /* 对话框是系统弹的，跟桥线程没关系：点是/点否都得主动回投网页层。 */
                    Context c = sApp;
                    try { Bridge.shizukuEvent(ok, c == null ? "" : status(c)); }
                    catch (Throwable ignored) { }
                }
            };
    private static boolean sHooked;

    private ShizukuShell() { }

    /** Shizuku 管理器是否装了。 */
    public static boolean installed(Context c) {
        if (c != null) sApp = c.getApplicationContext();
        try {
            c.getPackageManager().getPackageInfo(PKG, 0);
            return true;
        } catch (Throwable t) { return false; }
    }

    /** 挂上 binder 进出监听（只挂一次）。Shizuku 13.x 在 Android 15/16/17 上
     *  重启服务端较频繁，没有这个监听就只能靠轮询猜状态。 */
    private static void hookBinder(Context c) {
        if (c != null) sApp = c.getApplicationContext();
        if (sBinderHooked) return;
        synchronized (ShizukuShell.class) {
            if (sBinderHooked) return;
            sBinderHooked = true;
        }
        try {
            /* Sticky：如果 binder 早就到了，注册的瞬间就会回调一次。 */
            rikka.shizuku.Shizuku.addBinderReceivedListenerSticky(BINDER_IN);
        } catch (Throwable ignored) { }
        try { rikka.shizuku.Shizuku.addBinderDeadListener(BINDER_OUT); } catch (Throwable ignored) { }
    }

    /** 服务 binder 是否已就绪（Shizuku 正在运行且把 binder 推给了本应用）。
     *  R49：binder 是「推」进来的，冷启动时可能晚几百毫秒到；这里重试几次，
     *  避免首次点「请求授权」时因为抢跑而误报「Shizuku 未运行」。
     *  R52：新版服务端（13.7，支持 Android 16/17）启动更慢，重试窗口拉长到 ~2.4s。 */
    public static boolean alive() {
        return alive(2400);
    }

    /** 在 ms 毫秒内等待 binder 就绪（粘性监听当场生效，比轮询 ping 稳）。 */
    public static boolean alive(long ms) {
        hookBinder(sApp);
        long deadline = System.currentTimeMillis() + Math.max(0, ms);
        do {
            try {
                if (rikka.shizuku.Shizuku.pingBinder()) return true;
                if (rikka.shizuku.Shizuku.getBinder() != null) return true;
            } catch (Throwable ignored) { }
            if (sBinderAt > 0 && System.currentTimeMillis() - sBinderAt < 60000L) {
                try { if (rikka.shizuku.Shizuku.pingBinder()) return true; } catch (Throwable ignored) { }
            }
            try { Thread.sleep(100); } catch (Throwable ignored) { }
        } while (System.currentTimeMillis() < deadline);
        return false;
    }

    /** 单次探测（不重试）—— 给每次刷新界面状态用，避免拖慢桥线程。 */
    public static boolean aliveFast() {
        try { return rikka.shizuku.Shizuku.pingBinder(); }
        catch (Throwable t) { return false; }
    }

    /** Shizuku 管理器版本名（如 13.2.1.r958.5f9516b；没装返回空串）。 */
    public static String managerVersionName(Context c) {
        try { return c.getPackageManager().getPackageInfo(PKG, 0).versionName; }
        catch (Throwable t) { return ""; }
    }

    /** 管理器版本号（versionCode；拿不到返回 0）。 */
    @SuppressWarnings("deprecation")
    public static int managerVersionCode(Context c) {
        try { return c.getPackageManager().getPackageInfo(PKG, 0).versionCode; }
        catch (Throwable t) { return 0; }
    }

    /**
     * 本应用的 manifest 是否声明了 {@code moe.shizuku.manager.permission.API_V23}。
     *
     * <p>R53：这是 binder 能不能推进来的**硬条件**。Shizuku 服务端的 BinderSender
     * 对每个包做 {@code getPackageInfo(pkg, GET_PERMISSIONS)}，requestedPermissions
     * 里没有 API_V23 就静默跳过（连错误日志都不打），客户端侧只会看到「没有 binder」。
     */
    public static boolean declaresApiPermission(Context c) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager().getPackageInfo(
                    c.getPackageName(), PackageManager.GET_PERMISSIONS);
            if (pi.requestedPermissions != null) {
                for (String p : pi.requestedPermissions) {
                    if ("moe.shizuku.manager.permission.API_V23".equals(p)) return true;
                }
            }
        } catch (Throwable ignored) { }
        return false;
    }

    /** 管理器版本是否 >= major.minor（版本名解析失败按「不确定」处理）。 */
    private static boolean managerAtLeast(Context c, int major, int minor) {
        String vn = managerVersionName(c);
        if (vn == null || vn.isEmpty()) return false;
        String[] p = vn.split("\\.");
        try {
            int a = Integer.parseInt(p[0].replaceAll("[^0-9]", ""));
            int b = p.length > 1 ? Integer.parseInt(p[1].replaceAll("[^0-9]", "")) : 0;
            return a > major || (a == major && b >= minor);
        } catch (Throwable t) { return false; }
    }

    /** 自检：一次拿到全部细节，供设置页显示「到底卡在哪一步」。 */
    public static org.json.JSONObject probe(Context c) {
        org.json.JSONObject o = new org.json.JSONObject();
        hookBinder(c);
        boolean inst = installed(c);
        boolean binderResolvable = false;
        try {
            binderResolvable = c.getPackageManager().resolveContentProvider(
                    c.getPackageName() + ".shizuku", 0) != null;
        } catch (Throwable ignored) { }
        boolean a = inst && alive(1200);
        boolean g = a && granted();
        try {
            o.put("installed", inst).put("alive", a).put("granted", g)
                    .put("provider", binderResolvable).put("status", status(c))
                    .put("version", a ? version() : 0)
                    .put("patch", a ? patch() : 0)
                    .put("uid", a ? uid() : -1)
                    .put("denied", sDeniedForever)
                    .put("preV11", preV11())
                    /* R53：诊断字段 —— binder 没到时也要能看出是哪一环。 */
                    .put("apiPerm", declaresApiPermission(c))
                    .put("manager", managerVersionName(c))
                    .put("managerCode", managerVersionCode(c))
                    .put("sdk", android.os.Build.VERSION.SDK_INT);
        } catch (Throwable ignored) { }
        return o;
    }

    /** Shizuku 服务端主版本（拿不到返回 0）。13.7 起支持 Android 16/17。 */
    public static int version() {
        try { return rikka.shizuku.Shizuku.getVersion(); } catch (Throwable t) { return 0; }
    }

    public static int patch() {
        try { return rikka.shizuku.Shizuku.getServerPatchVersion(); } catch (Throwable t) { return 0; }
    }

    /** 服务端 uid：0 = root 模式，2000 = ADB（shell）模式。 */
    public static int uid() {
        try { return rikka.shizuku.Shizuku.getUid(); } catch (Throwable t) { return -1; }
    }

    public static boolean preV11() {
        try { return rikka.shizuku.Shizuku.isPreV11(); } catch (Throwable t) { return false; }
    }

    /** 打开 Shizuku 管理器，让它把 binder 重新推给本应用。 */
    public static void openApp(Context c) {
        if (c == null) return;
        try {
            android.content.Intent i = c.getPackageManager().getLaunchIntentForPackage(PKG);
            if (i != null) {
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            }
        } catch (Throwable ignored) { }
    }

    /** 本应用是否已拿到 Shizuku 授权。 */
    public static boolean granted() {
        try {
            return rikka.shizuku.Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) { return false; }
    }

    /** 一句话状态，给设置页与提示用。 */
    public static String status(Context c) {
        /* R56：状态查询本身也要挂粘性监听，否则首次进设置页时 binder 事件已经被错过，
           后面再点授权就会误报「没有收到 binder」。 */
        hookBinder(c);
        if (!installed(c)) return "未安装 Shizuku";
        if (!aliveFast()) {
            /* R53：binder 没到时逐环排查，别再只给一句含糊的「没有收到 binder」。
               实测（Android 11 + Shizuku 13.2.1）：服务端只给 requestedPermissions 里
               声明了 API_V23 的包推 binder，缺声明时连错误日志都没有。 */
            if (!declaresApiPermission(c)) {
                return "没有收到 Shizuku 的 binder：本应用没有声明 moe.shizuku.manager.permission.API_V23"
                        + "（Shizuku 只给声明了它的应用推送 binder），请更新到修复后的版本";
            }
            int sdk = android.os.Build.VERSION.SDK_INT;
            String mv = managerVersionName(c);
            String cur = mv.isEmpty() ? "未知版本" : mv;
            if (sdk >= 36 && !managerAtLeast(c, 13, 7)) {
                return "没有收到 Shizuku 的 binder：Android " + sdk + " 需要 Shizuku 13.7 及以上，当前是 " + cur
                        + "，请先升级 Shizuku 服务端";
            }
            if (sdk >= 35 && !managerAtLeast(c, 13, 6)) {
                return "没有收到 Shizuku 的 binder：Android " + sdk + " 建议 Shizuku 13.7 及以上，当前是 " + cur
                        + "，升级后重试";
            }
            return "没有收到 Shizuku 的 binder：请打开 Shizuku 点「启动」（ADB / Root 两种方式都行），"
                    + "再回来点「请求授权」；如果刚安装或刚更新本应用，请在 Shizuku 里重启一次服务";
        }
        if (granted()) {
            int v = version(), p = patch();
            String who = uid() == 0 ? "root" : "ADB";
            return "已授权 · 服务端 " + v + (p > 0 ? "." + p : "") + "（" + who + " 身份）";
        }
        if (sDeniedForever || deniedForever()) {
            return "已拒绝授权：请打开 Shizuku →「授权应用」找到拾光机，手动允许后重试";
        }
        int v = version();
        if (v > 0 && v < 13) {
            return "Shizuku 服务端版本过旧（" + v + "），Android 14+ 请升级到 13.5 以上（Android 16/17 需 13.7）";
        }
        return "已就绪，尚未授权";
    }

    private static boolean deniedForever() {
        try { return rikka.shizuku.Shizuku.shouldShowRequestPermissionRationale(); }
        catch (Throwable t) { return false; }
    }

    /**
     * 请求授权。授权对话框由 Shizuku 弹出，人在手机上点「允许」后回调本方法登记的结果。
     *
     * <p>R52（Android 16/17 适配）：新版服务端（13.7）的 binder 是异步推来的，
     * 且「拒绝且不再询问」之后 {@code requestPermission} 会直接抛异常而不再弹窗。
     * 这里因此分三步：等 binder → 已授权直接返回 → 请求；请求失败时把原因写进状态，
     * 由设置页引导用户去 Shizuku 里手动恢复，而不是显示一个含糊的「未授权」。</p>
     *
     * @return true = 已授权；false = 被拒绝或没弹出来
     */
    public static boolean request(Activity a, long waitMs) {
        if (a != null) sApp = a.getApplicationContext();
        hookBinder(a);
        if (!alive(2600)) {
            /* R53：以前这里静默 return false，前端只能显示一个没有原因的失败。 */
            Context c = sApp;
            try { Bridge.shizukuEvent(false, c == null ? "没有收到 Shizuku 的 binder" : status(c)); }
            catch (Throwable ignored) { }
            return false;
        }
        if (granted()) { sDeniedForever = false; return true; }
        if (deniedForever()) {
            sDeniedForever = true;
            Context c = sApp;
            try { Bridge.shizukuEvent(false, c == null ? "" : status(c)); } catch (Throwable ignored) { }
            return false;
        }
        try {
            if (!sHooked) {
                rikka.shizuku.Shizuku.addRequestPermissionResultListener(LISTENER);
                sHooked = true;
            }
        } catch (Throwable ignored) { }
        sPending = null;
        /* requestPermission 内部会去拉起 Shizuku 的确认界面：必须从主线程调用，
           后台桥线程直接调在某些 ROM 上会因为没有 Looper 而抛异常。 */
        final boolean[] threw = new boolean[1];
        Runnable ask = new Runnable() {
            @Override public void run() {
                try { rikka.shizuku.Shizuku.requestPermission(REQ_CODE); }
                catch (Throwable t) { threw[0] = true; }
            }
        };
        try {
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) ask.run();
            else new android.os.Handler(android.os.Looper.getMainLooper()).post(ask);
        } catch (Throwable t) { try { ask.run(); } catch (Throwable ignored) { } }
        /* 对话框是异步的：这里等一会儿再回填 UI，等不到就当作「等用户点」。 */
        try {
            if (waitMs > 0) RESULT.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) { }
        if (sPending != null) return sPending;
        if (threw[0] && !granted()) {
            /* 抛异常通常意味着「被永久拒绝」或服务端与客户端 API 版本不匹配。 */
            sDeniedForever = deniedForever();
            if (!sDeniedForever) {
                try {
                    Context c = sApp;
                    Bridge.shizukuEvent(false, "请求授权失败："
                            + (c == null ? "请确认 Shizuku 正在运行且版本不低于 13.5" : status(c)));
                } catch (Throwable ignored) { }
            }
        }
        return granted();
    }

    /** 用 Shizuku 的 shell 身份跑一条命令，返回输出（失败返回以 "!" 开头的说明）。 */
    public static String run(String cmd) { return run(cmd, 8000); }

    /** R101：可调超时 / 输出上限的版本，给工具箱的「本地 Shell」用。 */
    public static String run(String cmd, long timeoutMs) {
        if (cmd == null || cmd.trim().isEmpty()) return "!命令为空";
        if (!alive()) return "!Shizuku 没在运行";
        if (!granted()) return "!还没有 Shizuku 授权";
        moe.shizuku.server.IRemoteProcess rp = null;
        try {
            moe.shizuku.server.IShizukuService svc = moe.shizuku.server.IShizukuService.Stub.asInterface(
                    new rikka.shizuku.ShizukuBinderWrapper(rikka.shizuku.Shizuku.getBinder()));
            rp = svc.newProcess(new String[]{"sh", "-c", cmd.trim()}, null, null);
            if (rp == null) return "!Shizuku 拒绝创建进程";
            StringBuilder sb = new StringBuilder();
            InputStream in = null;
            try {
                ParcelFileDescriptor fd = rp.getInputStream();
                if (fd == null) return "!读不到输出";
                in = new ParcelFileDescriptor.AutoCloseInputStream(fd);
                byte[] buf = new byte[4096];
                int n;
                long deadline = System.currentTimeMillis() + Math.max(1000, timeoutMs);
                while ((n = in.read(buf)) > 0) {
                    sb.append(new String(buf, 0, n, "UTF-8"));
                    if (sb.length() > 12000 || System.currentTimeMillis() > deadline) break;
                }
            } finally {
                try { if (in != null) in.close(); } catch (Throwable ignored) { }
            }
            try { rp.waitForTimeout(2000, "sh"); } catch (Throwable ignored) { }
            try { rp.destroy(); } catch (Throwable ignored) { }
            return sb.toString();
        } catch (Throwable t) {
            try { if (rp != null) rp.destroy(); } catch (Throwable ignored) { }
            return "!Shizuku 执行失败：" + t;
        }
    }
}

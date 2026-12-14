package app.rewind.tm;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.provider.DocumentsContract;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** WebView host. Every framework interaction is guarded so a single OEM quirk
 *  cannot take the whole app down on launch. */
public class MainActivity extends Activity {
    private static final int REQ_IMPORT = 4201;
    private static final int REQ_DEVICE_UNLOCK = 4202;
    private static final int REQ_POST_NOTIF = 3301;
    private static final int REQ_QUICK_NOTIF = 3302;
    private static final int REQ_LOG_SAVE = 4203;
    private static final int REQ_QR_WRITE = 3303;
    private static final int REQ_PORTAL = 4207;
    private static final int REQ_PICK_DIR = 4208;
    private static final int REQ_GALLERY = 4209;
    private static final int REQ_SC_PICK = 4233;
    private static final int REQ_VAULT_IMPORT = 4210;
    private static final int REQ_BM_IMPORT = 4219;
    /* 原来和 REQ_BM_IMPORT 撞成同一个值，导入书签会被当成截屏结果处理 */
    private static final int REQ_CAPTURE = 4211;
    private static final int REQ_CAST = 4220;
    private static final int REQ_BUBBLE = 4212;
    private static final int REQ_BUBBLE_FOLDER = 4217;
    private static final int REQ_MEDIA_IMAGES = 4213;
    private static final int REQ_XFER = 4214;
    /* 文件盒选择文件夹整包发送。 */
    private static final int REQ_XFER_DIR = 4232;
    private static final int REQ_SHARE_ADD = 4215;
    private static final int REQ_SHARE_TREE = 4216;
    /* 自动化任务导出 / 导入（.raa） */
    private static final int REQ_AUTO_EXPORT = 4221;
    private static final int REQ_AUTO_IMPORT = 4222;
    private String mPickDirWhich = "", mGalleryCat = "file";
    /** 单条自动化导出时的任务 id（空 = 导出全部） */
    private String mAutoExportId = "";
    private String mPortalKind = "file", mPortalPeer = "";
    /**  传输：当前选中的目标设备与系统分享进来待发送的文件。 */
    private final java.util.List<String> mXferTargets = new java.util.ArrayList<>();
    private final java.util.List<String> mXferPending = new java.util.ArrayList<>();

    private WebView mWeb;
    /** 前台补读剪切板必须等窗口真正拿到焦点，否则系统直接拒绝。 */
    private final Handler mClipHandler = new Handler(Looper.getMainLooper());
    private Bridge mBridge;
    private ValueCallback<Uri[]> mFilePath;
    private boolean mLocked, mReceiverOn, mAuthShown, mNotifAsked, mKeepAliveShown, mLockHintShown;
    /** 导入 .raa 后等网页就绪再刷新自动化列表。 */
    private boolean mAutoImported = false;
    private AlertDialog mPermDialog;
    private final java.util.List<TextView> mPermStates = new java.util.ArrayList<>();
    private final java.util.List<String> mPermKinds = new java.util.ArrayList<>();
    private long mPendingRestore = -1L;
    private String mPendingQr = null;
    /* 应用自己发起的系统 Activity（选文件 / 授权 / 系统验证）不算「离开应用」，
       否则「立即锁定」会在选完文件回来时无谓地要求重新输 PIN。 */
    private int mPendingResult;
    private long mPendingAt;

    private final BroadcastReceiver mReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String cats = i == null ? "" : i.getStringExtra(StenographerService.EXTRA_CATS);
            if (!mLocked) refresh();
            /* 后台同步由 Manifest 静态注册的 SyncChangeReceiver 负责，
               这里只刷新 UI，避免与 Activity 生命周期绑定导致漏推。 */
        }
    };

    /* scrcpy 视频层。WebView 没法直接显示 Surface，所以由 Activity 在
       WebView 之上盖一个 SurfaceView，位置/尺寸由网页上报（CSS px）后换算成真像素。 */
    private FrameLayout mRoot;
    private android.view.SurfaceView mScrView;
    /** 原生视频层是否可见。弹窗打开 / 离开远程页 / 黑框滚出视野时收起来，
        避免独立 Surface 盖在软件界面上。 */
    private volatile boolean mScrVisible = true;
    /** surfaceCreated 第一次才启动会话；之后（切后台回来）只换解码输出面。 */
    private volatile boolean mScrStarted = false;
    /** 触摸注入串行执行：连续 tap/swipe 必须按顺序写进控制通道。 */
    static final java.util.concurrent.ExecutorService SCR_INJECT =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "rewind-screen-inject");
                t.setDaemon(true);
                return t;
            });


    /** 收起独立视频层。SurfaceView 是独立于网页的合成层，只把它变透明
        不够 —— 还要把 View 从绘制树里拿掉，网页弹窗才不会留一块空洞。
        surface 重建时由 surfaceCreated 里的 rebind 换输出面，不重连会话。 */


    /* 远程控制的「浮窗」——把整个软件（连投屏画面）交给系统画中画，
       切到别的应用后小窗仍浮在屏幕上。设备不支持 PiP 时前端降级成页内小窗。 */


    @Override public void onPictureInPictureModeChanged(boolean inPip,
                                                        android.content.res.Configuration cfg) {
        super.onPictureInPictureModeChanged(inPip, cfg);
        /* 小窗里只留画面：网页用 body.pip-mode 收起工具栏，再触发一次 resize
           让 scrcpy 的 Surface 跟着新窗口尺寸重新对齐。 */
        try {
            if (mWeb != null) mWeb.post(() -> {
                try {
                    mWeb.evaluateJavascript(
                            "document.body.classList.toggle('pip-mode'," + inPip + ");"
                            + "window.dispatchEvent(new Event('resize'));", null);
                    /* PiP 的窗口尺寸是异步生效的，等系统把窗口缩好再重算一次
                       Surface 矩形，否则仍按旧坐标画，只露出一个角。 */
                    mWeb.postDelayed(() -> {
                        try {
                            mWeb.evaluateJavascript(
                                    "window.dispatchEvent(new Event('resize'));", null);
                        } catch (Throwable ignored) { }
                    }, 450);
                } catch (Throwable ignored) { }
            });
        } catch (Throwable ignored) { }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        installCrashLogger();
        super.onCreate(savedInstanceState);
        try { Prefs.reload(this); } catch (Throwable ignored) { }
        /* 桌面图标对齐到已保存的配色。内部有「与上次一致就返回」的短路，
           所以正常启动不会产生任何 IPC，也不会让启动器重绘图标。
           用户关掉「同步替换应用图标」后，启动时就不能再把图标拉回当前配色 ——
           否则关掉开关等于没关，下次开应用图标又变了。 */
        try {
            if (Prefs.settings().optBoolean("paletteIcon", false)) {
                IconSwitch.apply(this, Prefs.settings().optString("palette", "olive"));
            }
        } catch (Throwable ignored) { }
        try { CleanupScheduler.schedule(this); } catch (Throwable ignored) { }

        FrameLayout root = new FrameLayout(this);
        mRoot = root;
        root.setBackgroundColor(Color.parseColor("#FFF4F6FB"));
        root.setFitsSystemWindows(true);
        try {
            // LAYER_TYPE_HARDWARE on WebView crashes on a few GPU drivers; use default.
            mWeb = new WebView(this);
            root.addView(mWeb, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        } catch (Throwable t) {
            writeCrashLog(t);
            TextView err = new TextView(this);
            err.setText("无法初始化系统 WebView，请更新 Android System WebView 后重试。");
            err.setPadding(48, 48, 48, 48);
            err.setGravity(Gravity.CENTER);
            root.addView(err);
            mWeb = null;
        }
        setContentView(root);
        /* ADB 自检 / 开发期验证入口。只在 adb shell am start 带对应 extra 时执行，
           正常启动完全不走这里。
             - rw_probe：检查内置 Conscrypt 与 TLS1.3 exporter 是否可用
             - rw_connect / rw_pair / rw_watch：开发期端到端配对与连接验证 */

        if (mWeb != null) {
            try { configureWebView(); } catch (Throwable t) { writeCrashLog(t); }
            try { mWeb.loadUrl("file:///android_asset/www/index.html"); }
            catch (Throwable t) { writeCrashLog(t); }
        }
        /* 从文件管理器点开 .raa 时直接导入。 */
        applySecure();
        applyRecents();
    }




    /**
     * 网页端投屏开关的授权入口（由「网页管理」卡片上的开关触发）。
     * 先起前台服务再申请，Android 14+ 才不会因为「没有 mediaProjection 类型的前台服务」拒绝。
     */


    /** 关闭投屏：立刻释放虚拟屏与投影，网页端随即拿不到帧。 */


    /** 藏影阁：用系统文件选择器选取内容并登记引用，持久化读取授权。
     *  「文件夹」分类走 ACTION_OPEN_DOCUMENT_TREE，收的是整个目录的 tree URI。 */


    /** tree URI 取目录名。/tree/primary%3ADCIM → DCIM，取不到就退回「文件夹」。 */
    private String galleryFolderName(Uri u) {
        try {
            String seg = u == null ? null : u.getLastPathSegment();
            if (seg != null) {
                seg = Uri.decode(seg);
                int cut = Math.max(seg.lastIndexOf(':'), seg.lastIndexOf('/'));
                String n = (cut >= 0 ? seg.substring(cut + 1) : seg).trim();
                if (!n.isEmpty() && !n.matches("\\d+")) return n;
            }
        } catch (Throwable ignored) { }
        return "文件夹";
    }






    private void configureWebView() {
        WebSettings s = mWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        mWeb.setBackgroundColor(Color.parseColor("#FFF4F6FB"));
        mWeb.setHorizontalScrollBarEnabled(false);
        mWeb.setVerticalScrollBarEnabled(false);

        try { mBridge = new Bridge(this, mWeb); mWeb.addJavascriptInterface(mBridge, "TMBridge"); }
        catch (Throwable t) { writeCrashLog(t); }

        mWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                Uri u = req.getUrl();
                String scheme = u == null ? null : u.getScheme();
                return !("file".equalsIgnoreCase(scheme) || "about".equalsIgnoreCase(scheme)
                        || "data".equalsIgnoreCase(scheme));
            }
            @Override
            public void onPageFinished(WebView v, String url) {
                /* WebView 被后台回收后重建时，原生层兜底恢复到最后所在页面，
                   避免「短时切后台再回来就跳回首页」。
                   但如果是「分享完要跳到某个页面」进来的，绝对不能恢复上一个页面 ——
                   restoreView 会把刚跳到的「局域网分享」又盖回去，用户看到的就是
                   「文件加进去了，但没跳转」。 */
                if (!hasPortalIntent()) {
                    try {
                        String lv = Prefs.lastView(MainActivity.this);
                        if (lv != null && lv.matches("[a-zA-Z]+") && !mLocked)
                            eval("window.TM_APP && TM_APP.restoreView && "
                                    + "TM_APP.restoreView('" + lv + "')");
                    } catch (Throwable ignored) { }
                }
                if (!mAuthShown) { mAuthShown = true; maybeShowPermissions(); }
                if (mLocked) eval("window.TM_APP && TM_APP.lock && TM_APP.lock('unlock')");
                /* 页面就绪后再试一次「分享进来要落在某个页面」的跳转 ——
                   冷启动时 onResume 的第一次尝试常常发生在 JS 还没加载完之前，
                   以前重试窗口只有 3 秒，慢一点的机器就直接跳丢了。 */
                if (hasPortalIntent()) mWeb.postDelayed(MainActivity.this::consumePortalIntent, 260);
                /* 冷启动点开 .raa 时，导入发生在网页就绪之前 —— 这里把列表补刷一次。 */
                if (mAutoImported) {
                    mAutoImported = false;
                    for (int dd : new int[]{120, 500, 1000, 1800}) {
                        mWeb.postDelayed(() -> eval(
                                "window.TM_APP && TM_APP.autoImported && TM_APP.autoImported()"), dd);
                    }
                }
            }
        });

        mWeb.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onJsAlert(WebView v, String url, String msg, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this).setMessage(msg).setCancelable(false)
                        .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }
            @Override public boolean onJsConfirm(WebView v, String url, String msg, final JsResult r) {
                new AlertDialog.Builder(MainActivity.this).setMessage(msg).setCancelable(false)
                        .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm())
                        .setNegativeButton(android.R.string.cancel, (d, w) -> r.cancel())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }
            @Override public boolean onJsPrompt(WebView v, String url, String msg, String def,
                                                final JsPromptResult r) {
                final EditText et = new EditText(MainActivity.this);
                et.setText(def == null ? "" : def);
                et.setSingleLine(true);
                LinearLayout box = new LinearLayout(MainActivity.this);
                box.setOrientation(LinearLayout.VERTICAL);
                int p = dp(18);
                box.setPadding(p, p / 2, p, 0);
                box.addView(et, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                new AlertDialog.Builder(MainActivity.this).setMessage(msg).setView(box)
                        .setCancelable(false)
                        .setPositiveButton(android.R.string.ok, (d, w) -> r.confirm(et.getText().toString()))
                        .setNegativeButton(android.R.string.cancel, (d, w) -> r.cancel())
                        .setOnCancelListener(d -> r.cancel()).show();
                return true;
            }
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb,
                                                       WebChromeClient.FileChooserParams params) {
                if (mFilePath != null) mFilePath.onReceiveValue(null);
                mFilePath = cb;
                try { startActivityForResult(pickIntent(), REQ_IMPORT); }
                catch (Exception e) { mFilePath = null; toast("无法打开文件选择器"); return false; }
                return true;
            }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        try { Prefs.reload(this); } catch (Throwable ignored) { }
        applySecure();
        applyRecents();
        ensureNotifPermission();
        try { StenographerService.flushNow(); } catch (Throwable ignored) { }
        /* 从系统设置返回后立刻重算权限状态，不必退出欢迎弹窗再看一次。
           部分 ROM 的权限状态会延迟生效，追加两次延迟刷新。 */
        refreshPermissionRows();
        /* 从别的软件回来，WebView 与 Surface 都可能刚重建完，延时把视频层
           重新对齐一次黑框（会话本身不重连，见 surfaceCreated 的 rebind）。 */
        if (mWeb != null) mWeb.postDelayed(() -> {
            try { mWeb.evaluateJavascript("window.dispatchEvent(new Event('resize'));", null); }
            catch (Throwable ignored) { }
        }, 600);
        if (mWeb != null) {
            mWeb.postDelayed(this::refreshPermissionRows, 400);
            mWeb.postDelayed(this::refreshPermissionRows, 1200);
        }
        if (Prefs.needsUnlock(this)) showLock();
        else { mLocked = false; refresh(); }
        if (mWeb != null) mWeb.postDelayed(() -> { if (!mAuthShown) { mAuthShown = true; maybeShowPermissions(); } }, 1800);
        if (!mReceiverOn) {
            try {
                IntentFilter f = new IntentFilter(StenographerService.ACTION_RECORDS_CHANGED);
                // targetSdk 34+ requires an explicit export flag for dynamic receivers.
                if (Build.VERSION.SDK_INT >= 33)
                    registerReceiver(mReceiver, f, Context.RECEIVER_NOT_EXPORTED);
                else registerReceiver(mReceiver, f);
                mReceiverOn = true;
            } catch (Throwable t) { writeCrashLog(t); }
        }
    }

    @Override public void startActivityForResult(Intent i, int req) {
        mPendingResult++;
        mPendingAt = System.currentTimeMillis();
        super.startActivityForResult(i, req);
    }

    /** 用户主动离开（Home / 最近任务）时撤销内部跳转豁免，确保照常计时上锁。 */
    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        mPendingResult = 0;
        /* 换图标时被推迟关闭的旧 alias，趁用户离开应用补关 —— 前台关会把任务一起带走。 */
        try { IconSwitch.flushPending(this); } catch (Throwable ignored) { }
    }

    @Override protected void onPause() {
        super.onPause();
        /* 只有真正退到后台（按 Home / 返回退出 / 切应用）才记录时间戳。 */
        boolean internalJump = mPendingResult > 0
                && System.currentTimeMillis() - mPendingAt < 120_000L;
        if (!internalJump) {
            try { Prefs.markBackground(this); } catch (Throwable ignored) { }
        }
    }

    @Override protected void onDestroy() {
        try { if (mReceiverOn) { unregisterReceiver(mReceiver); mReceiverOn = false; } }
        catch (Throwable ignored) { }
        try { if (mWeb != null) mWeb.destroy(); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    private void showKeepAliveDialog() {
        if (mKeepAliveShown) return;
        mKeepAliveShown = true;
        DiagLog.w(this, "KeepAlive", "accessibility service no longer enabled");
        try {
            new AlertDialog.Builder(this)
                    .setTitle("记录服务已停止")
                    .setMessage("检测到「拾光机」的无障碍服务已被系统或清理软件关闭，输入记录会中断。\n\n"
                            + "建议重新开启无障碍，并开启自启动、把本应用加入电池优化白名单、"
                            + "在最近任务中锁定拾光机，避免再次被误杀。")
                    .setPositiveButton("开启无障碍", (d, w) -> openAccessibility())
                    .setNeutralButton("省电与自启动", (d, w) -> openSystem("battery"))
                    .setNegativeButton("稍后", null)
                    .show();
        } catch (Throwable t) { writeCrashLog(t); }
    }

    public void applySecure() {
        if (getWindow() == null) return;
        try {
            if (Prefs.secureScreen()) getWindow().setFlags(
                    WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
            else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        } catch (Throwable ignored) { }
    }

    /** 设置「在最近任务中隐藏」时，把本应用的所有任务卡片移出系统最近任务。 */
    public void applyRecents() {
        try {
            ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            boolean hide = Prefs.hideFromRecents();
            for (ActivityManager.AppTask t : am.getAppTasks()) t.setExcludeFromRecents(hide);
        } catch (Throwable ignored) { }
    }

    /** Android 13+ 常驻通知需要 POST_NOTIFICATIONS，开启设置后只申请一次。 */
    public void ensureNotifPermission() {
        if (mNotifAsked || Build.VERSION.SDK_INT < 33) return;
        if (!Prefs.persistentNotification()) return;
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        mNotifAsked = true;
        try { requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_QUICK_NOTIF); }
        catch (Throwable ignored) { }
    }

    public void refresh() { eval("window.TM_ANDROID && TM_ANDROID.refresh()"); }
    private void eval(String js) {
        if (mWeb == null) return;
        try { mWeb.post(() -> mWeb.evaluateJavascript(js, null)); } catch (Throwable ignored) { }
    }
    public void toast(final String msg) {
        runOnUiThread(() -> { try { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); }
            catch (Throwable ignored) { } });
    }


    /* --------------------------------------------------- permission dialog */

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private Intent pickIntent() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        return i;
    }

    /** Shown after the page loads whenever a required permission is missing. */
    public void maybeShowPermissions() {
        if (mLocked) { mAuthShown = false; return; } // 应用锁期间不叠加弹窗
        boolean acc = StenographerService.isEnabled(this);
        boolean notif = NotifyListener.isEnabled(this);
        if (acc) Prefs.markAccEnabled(this, true);
        if (acc && notif) return;
        /* 曾经开启过、现在检测不到：多半是被系统或清理软件结束，给出保活指引 */
        if (!acc && Prefs.accWasEnabled(this)) { showKeepAliveDialog(); return; }
        showPermissionDialogInternal();
    }


    public void showPermissionDialog() { showPermissionDialogInternal(); }

    /** Row order must match addPermRow calls below: 无障碍 / 通知使用权 /
     *  剪切板 / 通知显示权限 / 常驻通知栏。 */
    private boolean[] permStates() {
        boolean acc = StenographerService.isEnabled(this);
        boolean notif = NotifyListener.isEnabled(this);
        return new boolean[]{ acc, notif,
                NotifRestore.canPost(this), Prefs.persistentNotification() };
    }

    private void applyPermState(int idx, boolean ok) {
        if (idx < 0 || idx >= mPermStates.size()) return;
        TextView t = mPermStates.get(idx);
        final String kind = mPermKinds.get(idx);
        t.setText(ok ? "已开启" : "待开启 ›");
        t.setTextColor(Color.parseColor(ok ? "#1A9C72" : "#D9872A"));
        t.setClickable(!ok);
        t.setOnClickListener(ok ? null : v -> openSystem(kind));
    }

    /** Called from onResume so toggling a permission in system settings is
     *  reflected in the still-visible welcome dialog immediately. */
    private void refreshPermissionRows() {
        if (mPermDialog == null || !mPermDialog.isShowing()) return;
        boolean[] st = permStates();
        for (int k = 0; k < mPermStates.size() && k < st.length; k++) applyPermState(k, st[k]);
    }

    private void showPermissionDialogInternal() {
        if (mPermDialog != null && mPermDialog.isShowing()) return;
        boolean[] st = permStates();
        mPermStates.clear(); mPermKinds.clear();

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(12), dp(22), dp(4));

        TextView intro = new TextView(this);
        intro.setText("拾光机把输入过的文字与收到的通知保存在这台设备上，需要以下系统权限才能开始工作。");
        intro.setTextSize(13);
        intro.setTextColor(Color.parseColor("#4B5569"));
        intro.setLineSpacing(dp(3), 1);
        box.addView(intro);

        addPermRow(box, "无障碍服务", "记录各应用中的输入文字与逐帧变化，用于搜索和回放", "accessibility", 0, st);
        addPermRow(box, "通知使用权", "在本机归档通知与验证码，按类型分类管理", "notifications", 1, st);
        addPermRow(box, "通知显示权限", "仅在把归档通知恢复到通知栏时申请", "postNotifications", 2, st);
        addPermRow(box, "常驻通知栏", "可选：采集开关、暂停与恢复的快捷入口，在应用设置中开启",
                "persistent", 3, st);

        TextView privacy = new TextView(this);
        privacy.setText("所有内容默认仅存本机，导出与自动备份使用应用锁 PIN 码加密，导入恢复时需输入该 PIN 解密；数据不会上传到任何服务器。\n\n"
                + "无障碍服务可能被系统或清理软件结束：建议开启自启动、加入电池优化白名单，并在最近任务中锁定本应用。点每项的「待开启」可直达对应系统设置；「常驻通知栏」会打开本应用的设置页并定位到该条目。");
        privacy.setTextSize(11);
        privacy.setTextColor(Color.parseColor("#8A93A6"));
        privacy.setLineSpacing(dp(2), 1);
        privacy.setPadding(0, dp(12), 0, dp(4));
        box.addView(privacy);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.WHITE);
        bg.setCornerRadius(dp(20));
        sv.setBackground(bg);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setCustomTitle(dialogTitle())
                .setView(sv)
                .setPositiveButton(st[0] ? "通知授权" : "开启无障碍", (d, w) -> {
                    if (!st[0]) openAccessibility(); else openNotificationAccess();
                })
                .setNeutralButton("稍后", null);
        if (!st[0] && !st[1]) b.setNegativeButton("通知授权", (d, w) -> openNotificationAccess());
        try {
            mPermDialog = b.show();
            mPermDialog.setOnDismissListener(d -> {
                mPermStates.clear(); mPermKinds.clear(); mPermDialog = null;
            });
            refreshPermissionRows();
        } catch (Throwable t) { writeCrashLog(t); }
    }

    private TextView dialogTitle() {
        TextView t = new TextView(this);
        t.setText("欢迎使用拾光机");
        t.setTextSize(19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(Color.parseColor("#1C2333"));
        t.setPadding(dp(24), dp(22), dp(24), dp(6));
        return t;
    }

    private void addPermRow(LinearLayout box, String title, String desc,
                            String kind, int idx, boolean[] st) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(13), 0, dp(4));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        TextView a = new TextView(this);
        a.setText(title);
        a.setTextSize(14);
        a.setTypeface(Typeface.DEFAULT_BOLD);
        a.setTextColor(Color.parseColor("#1C2333"));
        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(11);
        d.setTextColor(Color.parseColor("#8A93A6"));
        d.setPadding(0, dp(2), 0, 0);
        text.addView(a); text.addView(d);
        TextView state = new TextView(this);
        state.setTextSize(11);
        state.setPadding(dp(10), 0, 0, 0);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(state);
        box.addView(row);
        mPermStates.add(state);
        mPermKinds.add(kind);
        applyPermState(idx, st[idx]);
    }

    public void openAccessibility() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { toast("请到系统设置 → 无障碍中开启「拾光机」"); }
    }
    public void openNotificationAccess() {
        /* 已经授权的话，顺手把「正在其他应用上层显示」的常驻提示清掉；
           还没授权时请求重绑，等用户开完权限由 onListenerConnected 兜底清理。 */
        try { NotifyListener.clearOverlayHintsNow(this); } catch (Throwable ignored) { }
        try {
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { toast("请到系统设置 → 通知使用权中开启「拾光机」"); }
    }

    /** 权限状态点击直达：无障碍 / 通知使用权 / 通知显示 / 电池优化 / 厂商自启动。 */
    /** 打开外部链接（设置里「去装 Shizuku」用）。 */
    public void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) { toast("没有能打开链接的应用"); }
    }

    public void openSystem(String kind) {
        try {
            if ("persistent".equals(kind)) {
                /* 常驻通知栏不是系统权限，而是本应用的设置项：
                   关掉欢迎弹窗后打开设置页并滚动高亮该条目。 */
                if (mPermDialog != null && mPermDialog.isShowing()) mPermDialog.dismiss();
                eval("window.TM_APP && TM_APP.focusSetting && "
                        + "TM_APP.focusSetting('persistentNotification')");
                return;
            }
            if ("accessibility".equals(kind)) { openAccessibility(); return; }
            if ("notifications".equals(kind)) { openNotificationAccess(); return; }
            if ("postNotifications".equals(kind)) {
                if (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_QUICK_NOTIF);
                    return;
                }
                Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                startActivity(i);
                return;
            }
            if ("mediaImages".equals(kind)) {
                /* 藏影阁自动收录相册截图需要读取图片权限 */
                if (Build.VERSION.SDK_INT >= 33) {
                    /* 视频扇区需要 READ_MEDIA_VIDEO，否则本机视频列不出来 */
                    if (checkSelfPermission("android.permission.READ_MEDIA_IMAGES")
                            != PackageManager.PERMISSION_GRANTED
                            || checkSelfPermission("android.permission.READ_MEDIA_VIDEO")
                            != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                "android.permission.READ_MEDIA_IMAGES",
                                "android.permission.READ_MEDIA_VIDEO"}, REQ_MEDIA_IMAGES);
                        return;
                    }
                } else if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(
                            new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                            REQ_MEDIA_IMAGES);
                    return;
                }
                Intent mi = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                mi.setData(Uri.parse("package:" + getPackageName()));
                startActivity(mi);
                return;
            }
            if ("battery".equals(kind) && Build.VERSION.SDK_INT >= 23) {
                Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                i.setData(Uri.parse("package:" + getPackageName()));
                startActivity(i);
                return;
            }
            if ("autostart".equals(kind) && openOemAutoStart()) return;
            Intent d = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            d.setData(Uri.parse("package:" + getPackageName()));
            startActivity(d);
        } catch (Throwable t) { toast("无法打开系统设置，请手动前往「设置 → 应用 → 拾光机」"); }
    }

    private boolean openOemAutoStart() {
        String[][] targets = {
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                {"com.letv.android.letvsafe", "com.letv.android.letvsafe.AutobootManageActivity"}
        };
        for (String[] t : targets) {
            try {
                Intent i = new Intent();
                i.setComponent(new ComponentName(t[0], t[1]));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /* ------------------------------------------------------------ app lock */

    public void showLock() { showLock(true); }

    /**
     * allowBio=false 时只显示 PIN 键盘。系统验证被用户取消后必须回落到键盘，
     * 否则遮罩永远不会出现，点一下「取消」就能进到设置页。
     */
    public void showLock(boolean allowBio) {
        if (mLocked && allowBio) return; /* 已经锁着就别重复弹系统验证 */
        mLocked = true;
        if (allowBio && Prefs.biometricReady(this) && Build.VERSION.SDK_INT >= 21) {
            try {
                KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                if (km != null && km.isDeviceSecure()) {
                    Intent i = km.createConfirmDeviceCredentialIntent("解锁拾光机", "使用屏幕锁验证身份");
                    if (i != null) { startActivityForResult(i, REQ_DEVICE_UNLOCK); return; }
                }
            } catch (Throwable t) { writeCrashLog(t); }
        }
        eval("window.TM_APP && TM_APP.lock && TM_APP.lock('unlock')");
    }

    public void unlockFromDevice(boolean ok) {
        if (ok) unlocked();
        else {
            toast("未通过验证，拾光机保持锁定");
            /* 系统验证被取消 / 失败后必须回到 PIN 键盘继续遮挡 */
            showLock(false);
        }
    }

    public void launchDeviceUnlock() {
        try {
            if (!Prefs.hasPin(this)) { toast("请先设置应用锁 PIN"); return; }
            KeyguardManager km = (KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
            if (km == null || !km.isDeviceSecure()) { toast("请先在系统中设置屏幕锁"); return; }
            Intent i = km.createConfirmDeviceCredentialIntent("解锁拾光机", "使用屏幕锁验证身份");
            if (i != null) startActivityForResult(i, REQ_DEVICE_UNLOCK);
            else toast("当前设备不支持系统解锁");
        } catch (Throwable t) { toast("无法调用系统解锁"); }
    }

    public void unlocked() {
        mLocked = false;
        Prefs.markUnlocked(this);
        eval("window.TM_APP && TM_APP.unlocked && TM_APP.unlocked()");
        refresh();
        mAuthShown = false;
        maybeShowPermissions();
    }


    /* --------------------------------------------------------------- I/O */

    /** Share merged clipboard text through the system share sheet. */
    public void shareText(String text) { shareText(text, "分享剪切板内容"); }

    public void shareText(String text, String title) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
            startActivity(Intent.createChooser(send, title == null ? "分享" : title));
        } catch (Throwable t) { toast("无法打开分享面板"); }
    }

    /** 详细日志：用系统文件选择器保存为 .txt，不申请任何存储权限。 */
    public void createLogDocument() {
        try {
            Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TITLE, "Rewind-log-" + new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss", java.util.Locale.CHINA).format(new java.util.Date()) + ".txt");
            startActivityForResult(i, REQ_LOG_SAVE);
            DiagLog.i(this, "Log", "export document requested");
        } catch (Throwable t) { toast("无法打开保存位置"); }
    }

    private boolean writeLogDocument(Uri u) {
        try (OutputStream os = getContentResolver().openOutputStream(u)) {
            if (os == null) return false;
            os.write(DiagLog.read(this).getBytes(StandardCharsets.UTF_8));
            os.flush();
            return true;
        } catch (Throwable t) { DiagLog.w(this, "Log", "write failed: " + t); return false; }
    }

    /** 赞赏码长按时保存到系统相册（Pictures/Rewind）。 */
    public void saveRewardQr(String name) {
        if (name == null || name.isEmpty()) name = "reward_qrcode.png";
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            mPendingQr = name;
            try { requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_QR_WRITE); }
            catch (Throwable t) { toast("无法申请存储权限"); }
            return;
        }
        final String asset = name;
        new Thread(() -> {
            boolean good = writeQr(asset);
            runOnUiThread(() -> toast(good ? "赞赏码已保存到相册 Pictures/Rewind" : "保存失败，请重试"));
        }).start();
    }

    private boolean writeQr(String asset) {
        try {
            byte[] png;
            try (InputStream in = getAssets().open("www/" + asset)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                png = bos.toByteArray();
            }
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, "Rewind-reward.png");
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Rewind");
                cv.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) return false;
                    os.write(png);
                    os.flush();
                }
                cv.clear();
                cv.put(MediaStore.Images.Media.IS_PENDING, 0);
                getContentResolver().update(uri, cv, null, null);
                DiagLog.i(this, "Donate", "reward QR saved to gallery");
                return true;
            }
            Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
            if (bmp == null) return false;
            String path = MediaStore.Images.Media.insertImage(getContentResolver(), bmp,
                    "Rewind-reward", "拾光机赞赏码");
            return path != null;
        } catch (Throwable t) { DiagLog.e(this, "Donate", "save QR: " + t); return false; }
    }

    /** 传送门「添加」：经系统文件选择器选取图片或文件，读取后加密发送。 */


    /** 从 content:// 取真实文件名；取不到时按 MIME 生成可读名称，
        不再把 document/1234 之类的路径片段当成文件名发出去（）。
        Downloads / 最近文件 provider 的 id 形如 msf:1000000123，
        旧逻辑会把它当文件名 → 对方收到的是「msf_1000000123」这种改名文件。
        现在只接受带扩展名、且不含 provider 前缀的片段。 */

    /** 系统文件选择器选目录：把 tree URI 折成公共 Download 下的相对路径。 */
    public void pickDownloadDir(String which) {
        mPickDirWhich = which;
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_PICK_DIR);
        } catch (Throwable t) { toast("无法打开系统文件选择器"); }
    }
    /** 局域网分享目录 —— 需要 tree URI 本身，不能折成显示名。 */


    /** 藏影阁「忽略列表」—— 选一个目录，折成绝对路径后可整棵跳过。 */


    /** 藏影阁「白名单」—— 选一个目录，开启后只有清单里的目录会被扫描。 */


    /** 局域网分享改「往清单里添东西」—— 多选文件。 */    public void pickShareFiles() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_SHARE_ADD);
        } catch (Throwable t) { toast("无法打开文件选择器"); }
    }

    /** 局域网分享 —— 添加一个目录（整棵子树共享）。 */


    /** tree URI → 绝对路径（primary: → /storage/emulated/0/…）；拿不到返回 ""。 */
    private String downloadTreeAbsPath(Uri u) {
        String id = "";
        try { id = DocumentsContract.getTreeDocumentId(u); } catch (Throwable ignored) { }
        if (id == null || id.isEmpty()) return "";
        int colon = id.indexOf(':');
        String vol = colon < 0 ? "primary" : id.substring(0, colon);
        String rel = colon < 0 ? id : id.substring(colon + 1);
        String base = "primary".equals(vol)
                ? android.os.Environment.getExternalStorageDirectory().getAbsolutePath()
                : "/storage/" + vol;
        return rel.isEmpty() ? base : base + "/" + rel;
    }


    private String downloadTreeLabel(Uri u) {
        String seg = u.getLastPathSegment() == null ? "" : u.getLastPathSegment();
        int colon = seg.indexOf(':');
        String rel = colon >= 0 ? seg.substring(colon + 1) : seg;
        int di = rel.indexOf("Download/");
        if (di >= 0) rel = rel.substring(di + 9);
        rel = rel.replace('\\', '/').replaceAll("[^\\w\\u4e00-\\u9fa5.\\-/]", "_");
        if (rel.isEmpty() || rel.equals("/")) rel = "Rewind/Selected";
        return rel;
    }

    /**
     * 通知点开的落地页。
     *  - 有 portal_peer 一律优先「进这个人的聊天」，不能被上一轮残留的
     *    open_view=transfer 抢走（这正是「点聊天通知却进了传输页」的原因）。
     *  - 页面还没加载好时不再静默丢弃，改成延时重试。
     */
    /** 这次启动 / 回到前台是不是带着「跳到某页」的指令。 */
    private boolean hasPortalIntent() {
        Intent i = getIntent();
        if (i == null) return false;
        String peer = i.getStringExtra("portal_peer");
        String view = i.getStringExtra("open_view");
        return (peer != null && !peer.isEmpty()) || (view != null && !view.isEmpty());
    }

    private void consumePortalIntent() { consumePortalIntent(0); }

    private void consumePortalIntent(int attempt) {
        Intent i = getIntent();
        if (i == null) return;
        String peer = i.getStringExtra("portal_peer");
        String view = i.getStringExtra("open_view");
        boolean hasPeer = peer != null && !peer.isEmpty();
        boolean hasView = view != null && !view.isEmpty();
        if (!hasPeer && !hasView) return;
        if (mWeb == null) return;
        if (mWeb.getUrl() == null) {
            if (attempt < 20) mWeb.postDelayed(() -> consumePortalIntent(attempt + 1), 400);
            return;
        }
        String js;
        if (hasPeer) {
            String safe = peer.replace("\\", "\\\\").replace("'", "\\'");
            js = "(function(){try{return !!(window.TM_APP&&TM_APP.openPortalChat)"
                    + "&&(TM_APP.openPortalChat('" + safe + "'),true);}catch(e){return false;}})()";
        } else if ("share".equals(view)) {
            /* 分享文件到局域网后要落在「局域网分享」卡片上 */
            js = "(function(){try{return !!(window.TM_APP&&TM_APP.openShare)"
                    + "&&(TM_APP.openShare(),true);}catch(e){return false;}})()";
        } else {
            String safeView = view.replace("\\", "\\\\").replace("'", "\\'");
            js = "(function(){try{return !!(window.TM_APP&&TM_APP.go)"
                    + "&&(TM_APP.go('" + safeView + "'),true);}catch(e){return false;}})()";
        }
        try {
            mWeb.evaluateJavascript(js, value -> {
                boolean done = "true".equals(value);
                if (done) {
                    if (hasPeer) i.removeExtra("portal_peer"); else i.removeExtra("open_view");
                } else if (attempt < 20) {
                    mWeb.postDelayed(() -> consumePortalIntent(attempt + 1), 400);
                }
            });
        } catch (Throwable t) {
            if (attempt < 20) mWeb.postDelayed(() -> consumePortalIntent(attempt + 1), 400);
        }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        /* 应用已在前台时，再点一个 .raa 也要能导入。 */
        if (mWeb != null) mWeb.postDelayed(this::consumePortalIntent, 350);
    }




    public void pickImport() {
        try { startActivityForResult(pickIntent(), REQ_IMPORT); }
        catch (Throwable t) { toast("无法打开文件选择器"); }
    }

    /** SyncClipboard 上传附件：选 1 个按原类型传，选多个打包成「分组」。 */
    public void pickScUpload() {
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                    | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i, REQ_SC_PICK);
        } catch (Throwable t) { toast("无法打开文件选择器"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (mPendingResult > 0) mPendingResult--;
        if (req == REQ_DEVICE_UNLOCK) {
            unlockFromDevice(res == RESULT_OK);
            return;
        }
        if (req == REQ_LOG_SAVE) {
            if (res == RESULT_OK && data != null && data.getData() != null) {
                final Uri u = data.getData();
                new Thread(() -> {
                    final boolean saved = writeLogDocument(u);
                    runOnUiThread(() -> toast(saved ? "详细日志已保存" : "日志保存失败"));
                }).start();
            }
            return;
        }
        if (req == REQ_SC_PICK) {
            if (res != RESULT_OK || data == null) return;
            final java.util.List<String> uris = new java.util.ArrayList<>();
            if (data.getClipData() != null) {
                android.content.ClipData cd = data.getClipData();
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null) uris.add(u.toString());
                }
            } else if (data.getData() != null) uris.add(data.getData().toString());
            if (uris.isEmpty()) return;
            for (String u : uris) {
                try {
                    getContentResolver().takePersistableUriPermission(Uri.parse(u),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable ignored) { }
            }
            toast(uris.size() > 1 ? "正在打包上传分组…" : "正在上传文件…");
            new Thread(() -> {
                final String msg;
                try {
                    msg = uris.size() > 1 ? SyncClipboard.pushGroup(this, uris, null)
                            : SyncClipboard.pushUri(this, uris.get(0), null);
                } catch (Throwable t) {
                    runOnUiThread(() -> toast("上传失败：" + (t.getMessage() == null ? "未知错误" : t.getMessage())));
                    return;
                }
                runOnUiThread(() -> toast(msg));
            }, "rewind-sc-pick").start();
            return;
        }
        if (req != REQ_IMPORT) return;
        if (mFilePath != null) {
            Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
            mFilePath.onReceiveValue(u == null ? null : new Uri[]{u});
            mFilePath = null;
        }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return;
                byte[] bytes = BackupWorker.readAll(in);
                runOnUiThread(() -> askImportPin(bytes));
            } catch (Exception e) {
                runOnUiThread(() -> toast("读取备份失败：" + e.getMessage()));
            }
        }).start();
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == REQ_QUICK_NOTIF || req == REQ_POST_NOTIF) {
            /* 用户刚给了通知权限，常驻通知栏按设置立刻拉起。 */
            try { QuickService.sync(this); } catch (Throwable ignored) { }
        }
    }

    /** 导入恒要求输入导出时的 PIN 码；即使本机已改 PIN，旧备份仍需旧 PIN 解密。 */
    private void askImportPin(byte[] bytes) {
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        et.setHint("导出时使用的 6–8 位 PIN 码");
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this)
                .setTitle("输入 PIN 码解密恢复")
                .setMessage("备份由导出时的应用锁 PIN 码加密。请输入该 PIN 码才能解密恢复；即使之后改过 PIN，仍以导出时的 PIN 为准。")
                .setView(box)
                .setPositiveButton("导入", (d, w) -> {
                    final String pin = et.getText().toString();
                    new Thread(() -> {
                        try {
                            int n = BackupWorker.importBytes(MainActivity.this, bytes, pin);
                            runOnUiThread(() -> { toast("已导入 " + n + " 条内容"); refresh(); });
                        } catch (Exception e) {
                            runOnUiThread(() -> toast("PIN 不正确或备份文件损坏"));
                        }
                    }).start();
                })
                .setNegativeButton("取消", null).show();
    }

    /* ------------------------------------------------ notification permission */

    /** 按需申请 POST_NOTIFICATIONS：授权后自动把待恢复通知放回通知栏。 */
    public void requestPostNotifications(long restoreId) {
        mPendingRestore = restoreId;
        if (Build.VERSION.SDK_INT < 33) { finishRestore(restoreId); return; }
        try {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIF);
        } catch (Throwable t) {
            mPendingRestore = -1L;
            toast("无法申请通知显示权限");
        }
    }



    private void finishRestore(long id) {
        mPendingRestore = -1L;
        new Thread(() -> {
            try {
                NotifRestore.restore(MainActivity.this, id);
                runOnUiThread(() -> toast("已恢复到通知栏"));
            } catch (Exception e) {
                runOnUiThread(() -> toast("恢复失败：" + e.getMessage()));
            }
        }).start();
    }

    /* 返回键先交给网页逐层回退（传输 → 传送门，其余子页 → 时光轴），
       网页明确说「到顶了」才真正退出，避免在传输页一按就整个软件退出。 */
    @Override
    public void onBackPressed() {
        if (mLocked) { super.onBackPressed(); return; }
        if (mWeb == null) { backOut(); return; }
        try {
            mWeb.evaluateJavascript(
                    "(function(){try{return (window.TM_ANDROID && TM_ANDROID.back"
                    + " && TM_ANDROID.back()) ? '1' : '0';}catch(e){return '0';}})()",
                    v -> { if (v == null || v.indexOf('1') < 0) backOut(); });
        } catch (Throwable t) { backOut(); }
    }

    private void backOut() {
        if (isFinishing()) return;
        try { super.onBackPressed(); } catch (Throwable ignored) { }
    }

    /* ----------------------------------------------------------- resilience */

    private void installCrashLogger() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            writeCrashLog(error);
            if (prev != null) prev.uncaughtException(thread, error);
        });
    }

    private void writeCrashLog(Throwable t) {
        try { DiagLog.e(this, "Crash", String.valueOf(t)); } catch (Throwable ignored) { }
        try {
            File f = new File(getFilesDir(), "crash.log");
            try (FileOutputStream os = new FileOutputStream(f, true)) {
                java.io.PrintWriter w = new java.io.PrintWriter(os);
                w.println("--- " + new java.util.Date() + " ---");
                t.printStackTrace(w);
                w.flush();
            }
        } catch (Throwable ignored) { }
    }


}

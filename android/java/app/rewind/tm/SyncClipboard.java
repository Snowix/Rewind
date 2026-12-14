package app.rewind.tm;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * R120/R121：SyncClipboard 文本剪切板同步，只对接当前版本（3.x）的 ProfileDto。
 *
 * <p>端点 {@code GET / PUT /SyncClipboard.json} + Basic Auth，字段为
 * {@code type / hash / text / hasData / dataName / size}；纯文本
 * {@code hash = SHA-256(text).toUpperCase()}，服务端会用它校验内联文本。
 * 老版 2.x 的 {@code Type / Clipboard / File} 明确不支持，读到会给出提示。</p>
 *
 * <p>3.x 协议的 {@code type} 还支持 Image / File / Group，但附件不内联在
 * profile 里，要走独立的二进制接口。本软件目前<b>只实现了纯文本</b>这一支，
 * 遇到带附件的 profile 会跳过并说明原因，不会把 hash 当正文写进剪切板。</p>
 *
 * <p>防回环是关键：远端内容写入本机系统剪切板前先写 {@code Prefs.lastClip}，
 * 采集服务再看到同一段文字会直接返回，不会又被当成「本机新复制」上传回去；
 * 同时用 lastHash 记住「本机与服务端当前一致的那份文本」。</p>
 */
public final class SyncClipboard {

    private static final String PROFILE_PATH = "/SyncClipboard.json";
    /** R136：附件（图片 / 文件 / 分组 zip）走这个前缀。 */
    private static final String FILE_PATH = "/file";
    private static final int TIMEOUT = 10_000;
    /** 超长文本不上传，避免一次把整个网页正文推到服务端。 */
    private static final int MAX_TEXT = 200_000;

    private static final Object LOCK = new Object();
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final ScheduledExecutorService SCHED =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "rw-sync-clipboard");
                t.setDaemon(true);
                return t;
            });

    private static ScheduledFuture<?> sTask;
    private static boolean sScheduled;
    private static int sScheduledSec = -1;
    /** 本机与服务端当前一致的内容 hash（大写 SHA-256）。 */
    private static volatile String sLastHash = "";
    /** 自动上传没成功时留待下次重试的本机文本。 */
    private static volatile String sPending = "";
    /** R137：上一次自动上传过的图片 URI，避免同一张图被连续复制触发多次上传。 */
    private static String sLastDataKey = "";
    private static volatile long sLastSyncAt;
    private static volatile String sNote = "未启用";

    private SyncClipboard() { }

    /* ------------------------------------------------------------ 配置 */

    /** 网页整包保存设置后调用；开关 / 地址 / 间隔变化才重建轮询。
     *  R126：间隔填 0 = 不轮询 —— 只在「本机复制后自动上传」和手动同步时工作，
     *  适合只想单向推送、不想让后台定时发请求的场景。 */
    public static void configure(Context c) {
        JSONObject s = Prefs.settings();
        boolean on = s != null && s.optBoolean("scEnable", false) && !url(s).isEmpty();
        int raw = interval(s);
        boolean poll = raw > 0;
        int sec = Math.max(5, Math.min(300, raw));
        synchronized (LOCK) {
            int sig = poll ? sec : -1;
            if (on == sScheduled && (!on || sig == sScheduledSec)) return;
            if (sTask != null) { sTask.cancel(false); sTask = null; }
            sScheduled = on;
            sScheduledSec = sig;
            if (!on) { sNote = "未启用"; return; }
            if (!poll) { sNote = "已开启，不轮询（复制或手动同步时触发）"; return; }
            sNote = "已开启，等待同步";
            final Context app = c.getApplicationContext();
            sTask = SCHED.scheduleWithFixedDelay(() -> tick(app),
                    1L, sec, TimeUnit.SECONDS);
        }
    }

    public static JSONObject status(Context c) {
        configure(c);
        JSONObject s = Prefs.settings();
        JSONObject r = new JSONObject();
        try {
            r.put("enable", s != null && s.optBoolean("scEnable", false));
            r.put("url", url(s));
            r.put("autoPush", s == null || s.optBoolean("scAutoPush", true));
            r.put("autoPull", s == null || s.optBoolean("scAutoPull", true));
            r.put("interval", interval(s));
            r.put("lastSyncAt", sLastSyncAt);
            r.put("msg", sNote);
        } catch (Throwable ignored) { }
        return r;
    }

    private static String url(JSONObject s) {
        return s == null ? "" : s.optString("scUrl", "").trim();
    }

    private static int interval(JSONObject s) {
        if (s == null) return 15;
        try { return Integer.parseInt(s.optString("scInterval", "15")); }
        catch (Throwable t) { return 15; }
    }

    /** 网页按钮传来的地址 / 账号 / 密码优先（用户可能刚填完还没触发保存）。 */
    private static JSONObject cfg(Context c, JSONObject a) {
        JSONObject s = Prefs.settings();
        JSONObject r = new JSONObject();
        String u = a == null ? "" : a.optString("url", "").trim();
        String user = a == null ? "" : a.optString("user", "").trim();
        String pass = a == null ? "" : a.optString("pass", "");
        try {
            r.put("url", u.isEmpty() ? url(s) : u);
            r.put("user", user.isEmpty() && s != null ? s.optString("scUser", "") : user);
            r.put("pass", pass.isEmpty() ? Prefs.syncClipboardPass(c) : pass);
            r.put("autoPush", s == null || s.optBoolean("scAutoPush", true));
            r.put("autoPull", s == null || s.optBoolean("scAutoPull", true));
            r.put("recvCopy", s == null || s.optBoolean("recvClipCopy", true));
        } catch (Throwable ignored) { }
        return r;
    }

    /* ------------------------------------------------------------ 入口 */

    /** 采集服务拿到新文本时调用；开启「自动上传」就立刻推一次。 */
    public static void onLocalClip(Context c, String text) {
        if (text == null || text.isEmpty()) return;
        String h = hash(text);
        synchronized (LOCK) {
            if (h.equals(sLastHash)) return;      // 这份内容两端已经一致
            sPending = text;
        }
        JSONObject s = Prefs.settings();
        if (s == null || !s.optBoolean("scEnable", false)
                || !s.optBoolean("scAutoPush", true) || url(s).isEmpty()) return;
        final Context app = c.getApplicationContext();
        SCHED.execute(() -> {
            if (!BUSY.compareAndSet(false, true)) return;
            try { pushNow(app, text, null); }
            catch (Throwable t) { sNote = "同步失败：" + shortMsg(t); }
            finally { BUSY.set(false); }
        });
    }

    /** R241：只记「待上传」，不自动推 —— 历史记录同步关闭时用，手动同步仍能带出去。 */
    public static void markPending(Context c, String text) {
        if (text == null || text.isEmpty()) return;
        String h = hash(text);
        synchronized (LOCK) {
            if (h.equals(sLastHash)) return;
            sPending = text;
        }
    }

    /** 手动「测试连接」：GET profile，能解析就认为服务端可用。 */
    public static String test(Context c, JSONObject a) throws Exception {
        JSONObject cf = cfg(c, a);
        Profile p = Profile.parse(request(cf, "GET", null));
        if (p.hasData) {
            return "连接成功 · 服务端当前是" + typ(p) + "内容"
                    + (p.dataName.isEmpty() ? "" : "（" + p.dataName + "）")
                    + (filesOn(c) ? "，同步时会把附件下载到本机" : "，「同步图片与文件」关着，只跳过");
        }
        return "连接成功 · 服务端当前是文本（" + p.text.length() + " 字）";
    }

    /** 手动「上传本机剪切板」：文字走文本，图片自动走 Image 类型。 */
    public static String push(Context c, JSONObject a) throws Exception {
        String text = a == null ? "" : a.optString("text", "");
        if (text.isEmpty()) text = currentText(c);
        if (text.isEmpty()) {
            android.net.Uri u = clipImageUri(c);
            if (u != null) {
                byte[] d = readUri(c, u);
                if (d != null && d.length > 0) {
                    String nm = Xfer.safeName(queryName(c, u));
                    if (nm.isEmpty()) nm = "Image_" + stamp() + ".png";
                    return pushBytes(c, d, nm, "Image", cfg(c, a));
                }
            }
        }
        return pushNow(c, text, cfg(c, a));
    }

    /** R241：剪切板里的文字记录「上传」用 —— 不受自动上传开关影响，明确操作就推。 */
    public static String pushText(Context c, String text) {
        if (text == null || text.trim().isEmpty()) return "没有可上传的文字";
        try { return pushNow(c, text, cfg(c, null)); }
        catch (Throwable t) { return "上传失败：" + shortMsg(t); }
    }

    /** 手动「下载远端剪切板」：即使 hash 没变也给出结果。 */
    public static String pull(Context c, JSONObject a) throws Exception {
        /* R248：这是明确的手动下载（卡片按钮 / 立即下载），跳过自动保存开关 */
        FORCE_ATTACH.set(true);
        try { return pullNow(c, cfg(c, a), true); }
        finally { FORCE_ATTACH.set(false); }
    }

    /** R121：剪切板页刷新 / 「立即同步」按钮 —— 不管轮询间隔，立刻跑一轮双向同步。 */
    public static String syncNow(Context c, JSONObject a) throws Exception {
        if (!BUSY.compareAndSet(false, true)) return "同步正在进行中";
        try { return syncOnce(c, cfg(c, a)); }
        finally { BUSY.set(false); }
    }

    /* ------------------------------------------------------------ 同步轮次 */

    private static void tick(Context c) {
        JSONObject s = Prefs.settings();
        if (s == null || !s.optBoolean("scEnable", false) || url(s).isEmpty()) return;
        if (!BUSY.compareAndSet(false, true)) return;
        try { syncOnce(c, cfg(c, null)); }
        catch (Throwable t) { sNote = "同步失败：" + shortMsg(t); }
        finally { BUSY.set(false); }
    }

    /**
     * 一轮双向同步：先拉远端，若远端有变化会清掉待上传文本（远端优先），
     * 否则把待上传的本机内容推上去。轮询与手动刷新共用同一套判定。
     */
    private static String syncOnce(Context c, JSONObject cf) throws Exception {
        JSONObject s = Prefs.settings();
        String down = null, up = null;
        if (s == null || s.optBoolean("scAutoPull", true)) {
            down = pullNow(c, cf, false);
        }
        String pending;
        synchronized (LOCK) { pending = sPending; }
        if (!pending.isEmpty() && (s == null || s.optBoolean("scAutoPush", true))) {
            up = pushNow(c, pending, cf);
        }
        if (down == null && up == null) return "已是最新，无需同步";
        if (down != null && up != null) return down + "；" + up;
        return down != null ? down : up;
    }

    private static String pullNow(Context c, JSONObject cf, boolean manual) throws Exception {
        Profile p = Profile.parse(request(cf, "GET", null));
        if (p.hasData) return pullData(c, cf, p, manual);
        if (p.text.isEmpty()) {
            if (manual) return "远端剪切板是空的";
            return null;
        }
        String h = p.hash.isEmpty() ? hash(p.text) : p.hash.toUpperCase(Locale.ROOT);
        boolean changed;
        synchronized (LOCK) {
            changed = !h.equals(sLastHash);
            if (!changed && !manual) return null;
        }
        /* 启动时两端可能本来就是同一份内容：只对齐 hash，不重复写剪切板 / 入库。 */
        boolean sameLocal = p.text.equals(Prefs.lastClip(c));
        if (!sameLocal) applyLocal(c, p.text, cf.optBoolean("recvCopy", true));
        synchronized (LOCK) {
            sLastHash = h;
            sPending = "";
            sLastSyncAt = System.currentTimeMillis();
            sNote = sameLocal ? "已同步 · " : "已下载远端 · ";
            sNote += clock(sLastSyncAt);
        }
        return "已下载远端剪切板（" + p.text.length() + " 字）";
    }

    private static String pushNow(Context c, String text, JSONObject cf) throws Exception {
        if (text == null || text.isEmpty()) {
            throw new IllegalStateException("本机剪切板为空，没有可上传的内容");
        }
        if (text.length() > MAX_TEXT) {
            throw new IllegalStateException("内容超过 20 万字，已跳过上传");
        }
        JSONObject use = cf == null ? cfg(c, null) : cf;
        String h = hash(text);
        /* 只发新版 3.x ProfileDto：服务端会用 hash 校验 text 是否为内联原文。 */
        JSONObject p = new JSONObject();
        p.put("type", "Text");
        p.put("hash", h);
        p.put("text", text);
        p.put("hasData", false);
        p.put("size", 0);
        request(use, "PUT", p.toString());
        synchronized (LOCK) {
            sLastHash = h;
            sPending = "";
            sLastSyncAt = System.currentTimeMillis();
            sNote = "已上传 · " + clock(sLastSyncAt);
        }
        return "已上传本机剪切板（" + text.length() + " 字）";
    }

    /* ============================== R136：图片 / 文件 / 分组 ==============================
       3.x 的附件不内联在 profile 里：profile 只带头（type / dataName / size / hash），
       正文走独立的 {@code /file/{dataName}} 二进制接口。
       Image / File 就是这个接口上的一个文件；Group 是一个 zip，profile 的 Text
       是包里的文件名清单（每行一个）。这里把三种都接上：
       下载后图片收进藏影阁，文件 / 解压后的分组落到下载目录。 */

    /** R248：手动「下载 / 上传」不受「自动保存同步文件」与「自动下载图片」限制 */
    private static final java.util.concurrent.atomic.AtomicBoolean FORCE_ATTACH =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** R248：本轮落盘结果，供剪切板卡片回填原记录 */
    private static volatile String sLastSavedPath = "";
    static String lastSavedPath() { return sLastSavedPath == null ? "" : sLastSavedPath; }

    private static boolean filesOn(Context c) {
        if (FORCE_ATTACH.get()) return true;
        try { return Prefs.scFiles(); } catch (Throwable t) { return true; }
    }

    private static String typ(Profile p) {
        return p == null || p.type == null || p.type.isEmpty() ? "附件" : p.type;
    }

    /** 远端是附件时的那一轮：先比 hash，真变了才下附件。 */
    private static String pullData(Context c, JSONObject cf, Profile p, boolean manual)
            throws Exception {
        if (p.dataName.isEmpty()) {
            throw new IllegalStateException("远端是" + typ(p) + "内容，但 profile 里没有附件名");
        }
        String h = (p.hash.isEmpty() ? p.dataName : p.hash).toUpperCase(Locale.ROOT);
        synchronized (LOCK) {
            if (h.equals(sLastHash)) {
                if (!manual) return null;
                return "远端附件没有变化（" + typ(p) + "）";
            }
        }
        boolean imageType = "Image".equalsIgnoreCase(p.type);
        /* R252：「自动保存同步文件 / 自动下载图片」只决定要不要把内容落到本机，
           记录本身必须留 —— 不开自动保存时用户仍能在列表里看到这条，再手动下载或打开。 */
        /* R255：图片只看「自动下载图片」，其它附件看「自动保存同步文件」——
           两个开关各管各的；以前图片被「自动保存同步文件」一起卡住，
           于是「开了图片自动下载却从来不下、也没有预览」。 */
        boolean autoSave = FORCE_ATTACH.get()
                || (imageType ? Prefs.scAutoImage() : filesOn(c));
        if (!autoSave) {
            String nm = Xfer.safeName(baseName(p.dataName));
            if (imageType) {
                ClipItems.addImage(c, null, nm, "", "sclip", p.dataName, p.size);
            } else {
                ClipItems.addFile(c, nm, p.size, mimeOf(p.dataName), "", "sclip", p.dataName);
            }
            synchronized (LOCK) {
                sLastHash = h;
                sPending = "";
                sLastSyncAt = System.currentTimeMillis();
                sNote = "已记录附件（未下载） · " + clock(sLastSyncAt);
            }
            return "远端有一个" + typ(p) + "「" + nm + "」：已记入剪切板，点「下载」再取内容";
        }
        byte[] data = getFile(cf, p.dataName);
        if (data == null || data.length == 0) {
            throw new IllegalStateException("附件下载失败：内容是空的");
        }
        DiagLog.i(c, "SyncClipboard", "pull " + typ(p) + " " + p.dataName
                + " (" + data.length + " B)");
        String desc = applyData(c, p, data);
        synchronized (LOCK) {
            sLastHash = h;
            sPending = "";
            sLastSyncAt = System.currentTimeMillis();
            sNote = "已下载" + typ(p) + " · " + clock(sLastSyncAt);
        }
        return desc;
    }

    /**
     * R256：附件落盘目录 —— 与手动下载共用 {@code /sdcard/Rewind/Clipboard}。
     *
     * <p>以前自动拉取落 {@code Rewind/SyncClipboard}、手动点「下载」落
     * {@code Rewind/Clipboard}，同一张图会在两个文件夹里各来一份，用户找起来很乱。
     * 现在两边统一走 {@link ClipItems#dir}，老目录里已有的文件顺手搬过来。</p>
     */
    private static File scDir(Context c) {
        File dir = ClipItems.dir(c);
        File old = Xfer.subDir(c, "SyncClipboard");
        if (old.exists() && !old.getAbsolutePath().equals(dir.getAbsolutePath())) {
            File[] fs = old.listFiles();
            if (fs != null) {
                for (File f : fs) {
                    if (!f.isFile()) continue;
                    File to = new File(dir, f.getName());
                    if (to.exists()) continue;
                    //noinspection ResultOfMethodCallIgnored
                    f.renameTo(to);
                }
            }
        }
        return dir;
    }

    /** 落盘：分组 → 解压到子目录；图片 → 直接存文件；其它 → 同名目录。 */
    private static String applyData(Context c, Profile p, byte[] data) throws Exception {
        sLastSavedPath = "";
        /* 附件名直接用服务端给的原名（只去掉路径与控制字符），不做别的改写。 */
        String name = Xfer.safeName(baseName(p.dataName));
        String lower = name.toLowerCase(Locale.ROOT);
        File dir = scDir(c);

        if ("Group".equalsIgnoreCase(p.type) || lower.endsWith(".zip")) {
            File zip = new File(dir, name);
            write(zip, data);
            String base = name.replaceAll("(?i)\\.zip$", "");
            File out = new File(dir, base.isEmpty() ? ("group-" + stamp()) : base);
            if (!out.exists()) out.mkdirs();
            int n = unzip(zip, out);
            /* R139：图片不再进藏影阁 —— 这里只统计，方便回执里说清楚。 */
            int imgs = countImages(out);
            sLastSavedPath = zip.getAbsolutePath();
            /* R241：分组也登记成一条文件记录，列表里能看到、能打开所在目录。 */
            ClipItems.addFile(c, zip.getName(), zip.length(), "application/zip",
                    zip.getAbsolutePath(), "sclip", p.dataName);
            return "已下载分组（" + n + " 个文件" + (imgs > 0 ? "，其中 " + imgs + " 张图片" : "")
                    + "）→ " + out.getAbsolutePath();
        }
        File f = new File(dir, name);
        write(f, data);
        sLastSavedPath = f.getAbsolutePath();
        String mime = mimeOf(lower);
        if ("Image".equalsIgnoreCase(p.type) || mime.startsWith("image/")) {
            /* R139：图片不进藏影阁；R241：改登记成剪切板里的图片记录（带缩略图预览）。 */
            ClipItems.addImage(c, android.graphics.BitmapFactory.decodeFile(f.getAbsolutePath()),
                    name, f.getAbsolutePath(), "sclip", p.dataName, f.length());
            return "已下载图片 " + name + " → " + f.getAbsolutePath();
        }
        /* R241：其它附件登记成文件记录，软件里只显示名称，可打开 / 上传。 */
        ClipItems.addFile(c, name, f.length(), mime, f.getAbsolutePath(), "sclip", p.dataName);
        return "已下载文件 " + name + " → " + f.getAbsolutePath();
    }

    /**
     * R252：按远端附件名（dataName）单独取一份，落到剪切板目录并返回文件。
     *
     * <p>SyncClipboard 服务端的附件是按 {@code /file/{dataName}} 存的，所以历史条目
     * 只要记住自己那一条的 dataName 就能精确下载，不需要重跑「取最新 profile」。</p>
     */
    static File fetchNamed(Context c, String dataName) throws Exception {
        String nm = baseName(dataName);
        if (nm.isEmpty()) throw new IllegalStateException("这条记录没有远端附件名");
        JSONObject cf = cfg(c, null);
        byte[] data = getFile(cf, nm);
        if (data == null || data.length == 0) {
            throw new IllegalStateException("服务器上没有「" + nm + "」的内容");
        }
        File dir = ClipItems.dir(c);
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, Xfer.safeName(nm));
        write(out, data);
        sLastSavedPath = out.getAbsolutePath();
        return out;
    }

    /** 本机图片上传（贴图 / 藏影阁 / 网页都能调）。 */
    public static String pushImage(Context c, android.graphics.Bitmap bmp, JSONObject a)
            throws Exception {
        if (bmp == null) throw new IllegalStateException("没有可上传的图片");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
        return pushBytes(c, out.toByteArray(), "Image_" + stamp() + ".png", "Image", a);
    }

    /**
     * R137：本机复制了一张图片（剪切板里是 content:// 且 mime 为 image/*）。
     *
     * <p>自动同步以前只认文字 —— 采集那边把图片的 URI 直接 coerceToText 成一段
     * 「content://…」字符串，于是远端永远收不到图，用户只能手动点「上传图片/文件」。
     * 这里补上：满足总开关 / 同步图片与文件 / 自动上传三个条件时，后台按 Image 推上去。</p>
     */
    public static void onLocalImage(Context c, String uriText) {
        if (uriText == null || uriText.trim().isEmpty()) return;
        JSONObject s = Prefs.settings();
        if (s == null || !s.optBoolean("scEnable", false)) return;
        if (!filesOn(c)) return;
        if (!s.optBoolean("scAutoPush", true)) return;
        if (url(s).isEmpty()) return;
        final String key = uriText.trim();
        synchronized (LOCK) {
            if (key.equals(sLastDataKey)) return;
            sLastDataKey = key;
        }
        /* 太大的图不自动传：用户可能只是复制了一张相册原图。 */
        try {
            android.net.Uri u = android.net.Uri.parse(key);
            long size = -1;
            try (android.os.ParcelFileDescriptor pfd =
                         c.getContentResolver().openFileDescriptor(u, "r")) {
                if (pfd != null) size = pfd.getStatSize();
            }
            if (size > 12L * 1024 * 1024) {
                synchronized (LOCK) { sNote = "图片超过 12 MB，自动上传已跳过"; }
                return;
            }
        } catch (Throwable ignored) { }
        final JSONObject cf = cfg(c, null);
        new Thread(() -> {
            try {
                String r = pushUri(c, key, cf);
                DiagLog.i(c, "SyncClipboard", r);
            } catch (Throwable t) {
                synchronized (LOCK) { sNote = "图片上传失败：" + shortMsg(t); }
                DiagLog.w(c, "SyncClipboard", "push image: " + t);
            }
        }, "rewind-sc-image").start();
    }

    /** 本机任意文件上传（content:// 或 file:// 都行）。 */
    public static String pushUri(Context c, String uriText, JSONObject a) throws Exception {
        if (uriText == null || uriText.trim().isEmpty()) {
            throw new IllegalStateException("没有指定要上传的文件");
        }
        android.net.Uri u = android.net.Uri.parse(uriText.trim());
        String name = queryName(c, u);
        if (name.isEmpty()) name = "File_" + stamp() + ".bin";
        byte[] data = readUri(c, u);
        if (data == null || data.length == 0) throw new IllegalStateException("读不到这个文件的内容");
        String type = "File";
        String mime = "";
        try { mime = c.getContentResolver().getType(u); } catch (Throwable ignored) { }
        if (mime == null) mime = "";
        if (mime.startsWith("image/")) type = "Image";
        return pushBytes(c, data, name, type, a);
    }

    /** 多个文件打成一个 Group（zip）上传，Text 里放文件名清单。 */
    public static String pushGroup(Context c, java.util.List<String> uriTexts, JSONObject a)
            throws Exception {
        if (uriTexts == null || uriTexts.isEmpty()) {
            throw new IllegalStateException("没有选择要上传的文件");
        }
        if (!filesOn(c)) {
            throw new IllegalStateException("「同步图片与文件」关着，先到设置里打开");
        }
        ByteArrayOutputStream bout = new ByteArrayOutputStream();
        java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>();
        try (java.util.zip.ZipOutputStream zos = new java.util.zip.ZipOutputStream(bout)) {
            for (String raw : uriTexts) {
                android.net.Uri u = android.net.Uri.parse(raw);
                String nm = Xfer.safeName(queryName(c, u));
                if (nm.isEmpty()) nm = "file-" + names.size();
                while (names.contains(nm)) nm = "_" + nm;
                names.add(nm);
                byte[] d = readUri(c, u);
                if (d == null) continue;
                zos.putNextEntry(new java.util.zip.ZipEntry(nm));
                zos.write(d);
                zos.closeEntry();
            }
        }
        if (names.isEmpty()) throw new IllegalStateException("这些文件都读不出来");
        StringBuilder sb = new StringBuilder();
        for (String n : names) { if (sb.length() > 0) sb.append('\n'); sb.append(n); }
        return pushBytes(c, bout.toByteArray(), "File_" + stamp() + ".zip", "Group", a, sb.toString());
    }

    public static String pushBytes(Context c, byte[] data, String name, String type, JSONObject a)
            throws Exception {
        return pushBytes(c, data, name, type, a, name);
    }

    /** 真正的上传：先 PUT 附件，再 PUT profile 指过去。 */
    /** R267：剪切板卡片手动点「上传」——不受「同步图片与文件」开关限制。
        自动同步 / 后台仍走原来的开关；这里只是用户明确点了一次上传。 */
    public static String pushManual(Context c, byte[] data, String name, String type)
            throws Exception {
        FORCE_ATTACH.set(true);
        try { return pushBytes(c, data, name, type, null); }
        finally { FORCE_ATTACH.set(false); }
    }

    public static String pushBytes(Context c, byte[] data, String name, String type,
                                   JSONObject a, String text) throws Exception {
        if (!filesOn(c)) {
            throw new IllegalStateException("「同步图片与文件」关着，先到设置里打开");
        }
        if (data == null || data.length == 0) throw new IllegalStateException("内容为空，不上传");
        JSONObject use = a == null ? cfg(c, null) : a;
        String contentHash = hashBytes(data);
        String dataName = Xfer.safeName(baseName(name));
        String typ = type == null || type.isEmpty() ? "File" : type;
        /* R138：服务端 3.x 的校验规则（FileProfile.SetTransferDataCore）：
           附件字节 hash 走 transferDataHash；profile 的 hash 必须等于
           SHA-256("{文件名}|{附件hash大写}")，否则 SetTransferData 抛
           InvalidDataException，服务端回 400 "Hash is not match data."。
           以前我们直接把附件 hash 当成 profile hash 发过去，附件能传上去、
           profile 一定 400 —— 这就是「手动上传成功了却提示失败」的原因。 */
        String profileHash = "Group".equalsIgnoreCase(typ)
                ? contentHash : combineHash(dataName, contentHash);
        putFile(use, dataName, data);
        JSONObject p = new JSONObject();
        p.put("type", typ);
        p.put("hash", profileHash);
        p.put("text", text == null ? dataName : text);
        p.put("hasData", true);
        p.put("dataName", dataName);
        p.put("transferDataHash", contentHash);
        p.put("size", data.length);
        request(use, "PUT", p.toString());
        /* 服务端可能自己重算 hash（分组按包内文件清单算），拉一次对齐，
           免得下一轮把自己的内容当成远端新内容又下载回来。 */
        String serverHash = profileHash;
        try {
            Profile got = Profile.parse(request(use, "GET", null));
            if (got != null && got.hash != null && !got.hash.isEmpty()) {
                serverHash = got.hash.toUpperCase(Locale.ROOT);
            }
        } catch (Throwable ignored) { }
        synchronized (LOCK) {
            sLastHash = serverHash;
            sPending = "";
            sLastSyncAt = System.currentTimeMillis();
            sNote = "已上传" + ("Image".equals(typ) ? "图片" : "文件") + " · " + clock(sLastSyncAt);
        }
        return "已上传" + ("Image".equals(typ) ? "图片" : "文件")
                + "（" + sizeStr(data.length) + "）";
    }

    /* ------------------------------------------------------------ 附件 HTTP */

    private static byte[] getFile(JSONObject cf, String dataName) throws Exception {
        try {
            return getFileOnce(cf, dataName);
        } catch (Exception first) {
            /* 桌面端是「先传附件再写 profile」，服务端归档可能慢半拍；
               404 / 400 时等一拍重试一次，别把一次竞态当成同步失败。 */
            String m = first.getMessage() == null ? "" : first.getMessage();
            if (!m.contains("404") && !m.contains("400") && !m.contains("HTTP 5")) throw first;
            try { Thread.sleep(800); } catch (InterruptedException ignored) { }
            return getFileOnce(cf, dataName);
        }
    }

    private static byte[] getFileOnce(JSONObject cf, String dataName) throws Exception {
        HttpURLConnection conn = openFile(cf, "GET", dataName);
        try {
            int code = conn.getResponseCode();
            check(code, conn, "附件");
            try (InputStream is = conn.getInputStream()) { return readBytes(is); }
        } finally { conn.disconnect(); }
    }

    private static void putFile(JSONObject cf, String dataName, byte[] data) throws Exception {
        HttpURLConnection conn = openFile(cf, "PUT", dataName);
        try {
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(data.length);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            try (OutputStream os = conn.getOutputStream()) { os.write(data); os.flush(); }
            check(conn.getResponseCode(), conn, "附件");
        } finally { conn.disconnect(); }
    }

    private static void check(int code, HttpURLConnection conn, String what) throws Exception {
        if (code == 401 || code == 403) {
            throw new IllegalStateException("账号或密码不正确（HTTP " + code + "）");
        }
        if (code < 200 || code >= 300) {
            String err = readAll(conn.getErrorStream());
            throw new IllegalStateException(what + "请求失败 HTTP " + code
                    + (err.isEmpty() ? "" : "：" + clip(err, 90)));
        }
    }

    /** 附件地址 = 服务器根 + /file/{dataName}；兼容用户直接填了 profile 地址。 */
    private static HttpURLConnection openFile(JSONObject cf, String method, String dataName)
            throws Exception {
        String u = cf.optString("url", "").trim();
        if (u.isEmpty()) throw new IllegalArgumentException("请填写 SyncClipboard 服务器地址");
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.toLowerCase(Locale.ROOT).endsWith("/syncclipboard.json")) {
            u = u.substring(0, u.length() - "/SyncClipboard.json".length());
        }
        /* R138：附件名按服务端给的原名请求，只做 URL 编码；以前又套了一层
           safeName，遇到带空格 / 特殊字符的文件名就会与服务器上的名字对不上，
           GET 直接 404，表现出来就是「服务器端复制的文件同步不过来」。 */
        String enc = android.net.Uri.encode(baseName(dataName));
        HttpURLConnection c = (HttpURLConnection) new URL(u + FILE_PATH + "/" + enc).openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT * 3);
        c.setInstanceFollowRedirects(true);
        c.setRequestMethod(method);
        auth(c, cf.optString("user", ""), cf.optString("pass", ""));
        return c;
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        if (in == null) return new byte[0];
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static byte[] readUri(Context c, android.net.Uri u) {
        try (InputStream is = c.getContentResolver().openInputStream(u)) {
            return readBytes(is);
        } catch (Throwable t) { return null; }
    }

    /** R241：附件名查询也供剪切板图片 / 文件记录复用。 */
    static String queryName(Context c, android.net.Uri u) {
        try (android.database.Cursor cur = c.getContentResolver().query(u, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int i = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (i >= 0) {
                    String n = cur.getString(i);
                    if (n != null && !n.trim().isEmpty()) return n.trim();
                }
            }
        } catch (Throwable ignored) { }
        String last = u == null ? "" : u.getLastPathSegment();
        return last == null ? "" : last;
    }

    private static void write(File f, byte[] data) throws Exception {
        File p = f.getParentFile();
        if (p != null && !p.exists()) p.mkdirs();
        try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
            os.write(data);
            os.flush();
        }
    }

    /** 解压（带 zip-slip 防护）；返回写出的文件数。 */
    private static int unzip(File zip, File outDir) {
        int n = 0;
        try (java.util.zip.ZipInputStream zin =
                     new java.util.zip.ZipInputStream(new java.io.FileInputStream(zip))) {
            java.util.zip.ZipEntry e;
            String root = outDir.getCanonicalPath() + File.separator;
            byte[] buf = new byte[8192];
            while ((e = zin.getNextEntry()) != null) {
                String nm = e.getName() == null ? "" : e.getName().replace('\\', '/');
                if (nm.isEmpty()) continue;
                File f = new File(outDir, nm);
                if (!f.getCanonicalPath().startsWith(root)) continue;   /* zip-slip */
                if (e.isDirectory()) { f.mkdirs(); continue; }
                File p = f.getParentFile();
                if (p != null && !p.exists()) p.mkdirs();
                try (java.io.FileOutputStream os = new java.io.FileOutputStream(f)) {
                    int len;
                    while ((len = zin.read(buf)) > 0) os.write(buf, 0, len);
                }
                n++;
            }
        } catch (Throwable ignored) { }
        return n;
    }

    /** R139：数一下解压出来的图片张数（只用于回执文案，不再登记进藏影阁）。 */
    private static int countImages(File dir) {
        int n = 0;
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return 0;
            for (File f : fs) {
                if (f.isDirectory()) { n += countImages(f); continue; }
                if (mimeOf(f.getName().toLowerCase(Locale.ROOT)).startsWith("image/")) n++;
            }
        } catch (Throwable ignored) { }
        return n;
    }

    private static String mimeOf(String lower) {
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".bmp")) return "image/bmp";
        if (lower.endsWith(".heic")) return "image/heic";
        return "";
    }

    private static void changed(Context c, String cats) {
        try {
            c.sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                    .putExtra(StenographerService.EXTRA_CATS, cats)
                    .setPackage(c.getPackageName()));
        } catch (Throwable ignored) { }
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(new Date());
    }

    private static String sizeStr(long n) {
        if (n < 1024) return n + " B";
        if (n < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", n / 1024f);
        return String.format(Locale.ROOT, "%.1f MB", n / 1024f / 1024f);
    }

    /** 远端文本落到本机：先记 lastClip 掐断采集回环，再写系统剪切板与「剪切板」记录。 */
    private static void applyLocal(Context c, String text, boolean recvCopy) {
        Prefs.setLastClip(c, text);
        if (recvCopy) {
            try {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("SyncClipboard", text));
            } catch (Throwable ignored) { }
        }
        if (Prefs.clipboardRecord()) {
            long id = Store.get(c).addClip(text, System.currentTimeMillis());
            if (id > 0) {
                c.sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                        .putExtra(StenographerService.EXTRA_CATS, "clipboard")
                        .setPackage(c.getPackageName()));
            }
        }
    }

    private static String currentText(Context c) {
        String t = Prefs.lastClip(c);
        if (t != null && !t.isEmpty()) return t;
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || cm.getPrimaryClip() == null) return "";
            ClipData.Item it = cm.getPrimaryClip().getItemAt(0);
            CharSequence cs = it.getText();
            return cs == null ? "" : cs.toString();
        } catch (Throwable t2) { return ""; }
    }

    /** 本机剪切板里如果是图片（content:// + image/*），返回它的 URI。 */
    private static android.net.Uri clipImageUri(Context c) {
        try {
            ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || cm.getPrimaryClip() == null
                    || cm.getPrimaryClip().getItemCount() == 0) return null;
            android.net.Uri u = cm.getPrimaryClip().getItemAt(0).getUri();
            if (u == null) return null;
            String m = c.getContentResolver().getType(u);
            return m != null && m.startsWith("image/") ? u : null;
        } catch (Throwable t) { return null; }
    }

    /* ------------------------------------------------------------ HTTP */

    private static String request(JSONObject cf, String method, String body) throws Exception {
        HttpURLConnection conn = open(cf.optString("url", ""), method,
                cf.optString("user", ""), cf.optString("pass", ""));
        try {
            if (body != null) {
                byte[] data = body.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(data.length);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                try (OutputStream os = conn.getOutputStream()) { os.write(data); }
            }
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                throw new IllegalStateException("账号或密码不正确（HTTP " + code + "）");
            }
            if (code == 404) {
                throw new IllegalStateException("找不到 /SyncClipboard.json：地址请填服务器根地址");
            }
            if (code < 200 || code >= 300) {
                String err = readAll(conn.getErrorStream());
                throw new IllegalStateException("服务端返回 HTTP " + code
                        + (err.isEmpty() ? "" : "：" + clip(err, 90)));
            }
            return "GET".equals(method) ? readAll(conn.getInputStream()) : "";
        } finally { conn.disconnect(); }
    }

    private static HttpURLConnection open(String raw, String method, String user, String pass)
            throws Exception {
        String u = raw == null ? "" : raw.trim();
        if (u.isEmpty()) throw new IllegalArgumentException("请填写 SyncClipboard 服务器地址");
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            throw new IllegalArgumentException("地址需以 http:// 或 https:// 开头");
        }
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        /* 允许直接填完整 profile 地址；否则按服务器根地址补 /SyncClipboard.json。 */
        if (!u.toLowerCase(Locale.ROOT).endsWith("/syncclipboard.json")) {
            u += PROFILE_PATH;
        }
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(TIMEOUT);
        c.setReadTimeout(TIMEOUT);
        c.setInstanceFollowRedirects(true);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        auth(c, user, pass);
        return c;
    }

    /** Basic Auth：账号为空就不加头（服务端可能没设鉴权）。 */
    private static void auth(HttpURLConnection c, String user, String pass) {
        if (user == null || user.isEmpty()) return;
        String rawAuth = user + ":" + (pass == null ? "" : pass);
        c.setRequestProperty("Authorization", "Basic " + Base64.encodeToString(
                rawAuth.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream is = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    /* ------------------------------------------------------------ 工具 */

    /** 新版服务端要求纯文本 hash = 大写 SHA-256(text)。 */
    private static String hash(String text) {
        return hashBytes(text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8));
    }

    /** 附件的 hash 用附件字节算，同样是大写 SHA-256。 */
    private static String hashBytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data == null ? new byte[0] : data);
            char[] hex = "0123456789ABCDEF".toCharArray();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(hex[(b >> 4) & 0xf]).append(hex[b & 0xf]);
            }
            return sb.toString();
        } catch (Throwable t) { return ""; }
    }

    /** R138：服务端的 profile hash = SHA-256("{文件名}|{附件 hash 大写}")。 */
    private static String combineHash(String fileName, String contentHash) {
        String name = fileName == null ? "" : fileName;
        String ch = contentHash == null ? "" : contentHash.toUpperCase(Locale.ROOT);
        return hash(name + "|" + ch);
    }

    /** 只取最后一段文件名（服务端也是按 Path.GetFileName 处理 dataName 的）。 */
    private static String baseName(String name) {
        String n = name == null ? "" : name.replace('\\', '/');
        int i = n.lastIndexOf('/');
        if (i >= 0) n = n.substring(i + 1);
        return n.trim();
    }

    /** 同一个 DTO 在不同服务端序列化时可能是 camelCase 或 PascalCase，两种都认。 */
    private static String pick(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, "");
            if (v != null && !v.isEmpty() && !"null".equals(v)) return v;
        }
        return "";
    }

    private static String clock(long ts) {
        try { return new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date(ts)); }
        catch (Throwable t) { return "刚刚"; }
    }

    private static String clip(String s, int n) {
        return s == null || s.length() <= n ? (s == null ? "" : s) : s.substring(0, n) + "…";
    }

    private static String shortMsg(Throwable t) {
        String s = t == null ? "未知错误" : (t.getMessage() == null ? String.valueOf(t) : t.getMessage());
        return clip(s, 60);
    }

    /** 只解析 3.x ProfileDto；遇到 2.x 的 Type/Clipboard/File 直接说明不兼容。 */
    private static final class Profile {
        String type = "";
        String text = "";
        String hash = "";
        String dataName = "";
        long size;
        boolean hasData;

        static Profile parse(String body) throws Exception {
            JSONObject o = new JSONObject(body == null ? "{}" : body);
            if ((o.has("Clipboard") || o.has("File"))
                    && !o.has("type") && !o.has("Type") && !o.has("text") && !o.has("Text")) {
                throw new IllegalStateException("服务器返回的是旧版 2.x 协议"
                        + "（Type / Clipboard / File），本软件只对接新版 3.x ProfileDto");
            }
            Profile p = new Profile();
            p.type = pick(o, "type", "Type");
            p.text = pick(o, "text", "Text");
            p.hash = pick(o, "hash", "Hash");
            p.dataName = pick(o, "dataName", "DataName");
            p.size = o.optLong("size", o.optLong("Size", 0L));
            p.hasData = o.optBoolean("hasData", false) || o.optBoolean("HasData", false)
                    || !p.dataName.isEmpty()
                    || (p.type.length() > 0 && !"Text".equalsIgnoreCase(p.type));
            return p;
        }
    }
}

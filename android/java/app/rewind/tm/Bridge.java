package app.rewind.tm;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;

/** Synchronous JS <-> Java API. Every action is guarded; failures become a
 *  friendly JSON result instead of an exception crossing into WebView. */
public final class Bridge {
    private final MainActivity mActivity;
    private final Context mCtx;
    private static Context sAppCtx;
    private final WebView mWeb;

    Bridge(MainActivity a, WebView w) {
        mActivity = a;
        mCtx = a.getApplicationContext();
        sAppCtx = mCtx;
        mWeb = w;
        /* Shizuku 授权对话框是异步的：点完「允许」再把结果回投网页层。 */
        sShizukuEvent = (granted, status) -> a.runOnUiThread(() -> mWeb.evaluateJavascript(
                "window.TM_APP && TM_APP.shizukuResult && TM_APP.shizukuResult("
                        + granted + "," + JSONObject.quote(status == null ? "" : status) + ")", null));
    }

    /** Shizuku 授权结果回投。 */
    public interface ShizukuHook { void onResult(boolean granted, String status); }
    public static volatile ShizukuHook sShizukuEvent;
    public static void shizukuEvent(boolean granted, String status) {
        /* 刚拿到授权时立刻绑定 shell 剪贴板服务，否则要等下一次复制才绑定，第一条会漏。 */
        if (granted && sAppCtx != null) {
            try { ClipboardShizuku.start(sAppCtx); } catch (Throwable ignored) { }
        }
        ShizukuHook h = sShizukuEvent;
        if (h != null) try { h.onResult(granted, status); } catch (Throwable ignored) { }
    }

    private static String ok() { return "{\"ok\":true}"; }
    private static String ok(String msg) {
        try { return new JSONObject().put("ok", true).put("msg", msg).toString(); }
        catch (Exception e) { return ok(); }
    }
    private static String fail(String msg) {
        try { return new JSONObject().put("ok", false).put("msg", msg).toString(); }
        catch (Exception e) { return "{\"ok\":false}"; }
    }
    /** 后台线程做完的 HTTP 操作把结果回投给网页 toast。 */
    private void async(String name, boolean success, String msg) {
        String js = "window.TM_ANDROID && TM_ANDROID.onAsync && TM_ANDROID.onAsync("
                + JSONObject.quote(name) + "," + success + ","
                + JSONObject.quote(msg == null ? "" : msg) + ")";
        try { mActivity.runOnUiThread(() -> mWeb.evaluateJavascript(js, null)); }
        catch (Throwable ignored) { }
    }
    private static long num(String s, String prefix) {
        if (s == null || !s.startsWith(prefix)) return -1L;
        try { return Long.parseLong(s.substring(prefix.length())); } catch (Exception e) { return -1L; }
    }





    /** 取域名做提示，AI 判断站点性质时有用。 */
    private static String siteOf(String url) {
        try {
            String u = url == null ? "" : url.trim();
            int s = u.indexOf("://");
            if (s >= 0) u = u.substring(s + 3);
            int e = u.indexOf('/');
            if (e >= 0) u = u.substring(0, e);
            return u;
        } catch (Throwable t) { return ""; }
    }



    /** 列出能播视频的应用（一个应用一条，不再列子 Activity）。 */
    /**
     * 默认视频播放器候选。
     * 旧实现只查 MATCH_DEFAULT_ONLY 的 video/*，导致「只声明 video/mp4 的播放器查不到」，
     * 而「声明了 video/* 却不是播放器的文件管理器 / 浏览器」被列进来。现在：
     * 1) 多 mime 合并查询（默认处理者优先）；
     * 2) 必须有启动入口（播放器都有桌面图标）；
     * 3) 排除文件管理器 / 浏览器 / 下载器 / 分享中转等明显不是播放器的包。
     */


    /** 能处理 video/* 但不具备播放能力的典型应用：文件管理器、浏览器、下载器、分享中转。 */
    private static boolean looksLikePlayer(android.content.pm.PackageManager pm,
                                           String pkg, String label) {
        try {
            if (pm.getLaunchIntentForPackage(pkg) == null) return false;
        } catch (Throwable t) { return false; }
        String low = (pkg + " " + (label == null ? "" : label)).toLowerCase();
        String[] bad = {"documentsui", "filemanager", "file manager", "mediaprovider",
                "browser", "chrome", "firefox", "webkit", "edge", "opera", "quark",
                "download", "downloader", "share", "upload", "transfer", "compressor",
                "archiver", "zip", "editor", "scanner", "telegram", "wechat", "whatsapp"};
        for (String b : bad) if (low.contains(b)) return false;
        return true;
    }

    /* --------------------------------------------------------------- read */

    @JavascriptInterface
    public String payload() {
        try { return Store.get(mCtx).payload(mCtx); } catch (Throwable t) { return "{}"; }
    }

    /** 真正的版本名（dev / release 由构建脚本注入到 Manifest）。 */
    public String versionName() {
        try {
            android.content.pm.PackageInfo pi = mCtx.getPackageManager()
                    .getPackageInfo(mCtx.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable t) { return ""; }
    }

    public int versionCode() {
        try {
            android.content.pm.PackageInfo pi = mCtx.getPackageManager()
                    .getPackageInfo(mCtx.getPackageName(), 0);
            return android.os.Build.VERSION.SDK_INT >= 28 ? (int) pi.getLongVersionCode()
                    : pi.versionCode;
        } catch (Throwable t) { return 0; }
    }

    @JavascriptInterface
    public String status() {        try {
            JSONObject o = new JSONObject();
            o.put("service", StenographerService.isEnabled(mCtx));
            o.put("notifyPermission", NotifyListener.isEnabled(mCtx));
            o.put("native", NativeDiff.available());
            o.put("abi", "arm64-v8a");
            /* 版本号不再写死 —— dev / release 两种构建共用同一份前端代码 */
            o.put("version", versionName());
            o.put("versionCode", versionCode());
            o.put("vaultDefaults", Prefs.vaultDefaults(mCtx));
            /* 密码本的「浏览器列表」（包名） */
            o.put("vaultBrowsers", Prefs.vaultBrowsers(mCtx));
            o.put("vaultBrowserLabels", Prefs.vaultBrowserLabels(mCtx));
            o.put("serviceAlive", StenographerService.serviceAlive());
            o.put("postNotif", NotifRestore.canPost(mCtx));
            /* SyncClipboard 状态行 + 应用启动即按设置启停轮询。 */
            o.put("sc", SyncClipboard.status(mCtx));
            /* Shizuku：授权后剪切板走 shell 进程读取，后台复制也能记录。 */
            o.put("shizuku", ShizukuShell.status(mCtx));
            o.put("shizukuGranted", ShizukuShell.granted());
            o.put("shizukuAlive", ShizukuShell.aliveFast());
            o.put("shizukuInstalled", ShizukuShell.installed(mCtx));
            return o.toString();
        } catch (Exception e) { return "{}"; }
    }

    @JavascriptInterface
    public String diff(String prev, String cur) {
        try { String h = NativeDiff.safeDiff(prev, cur); return h == null ? "" : h; }
        catch (Throwable t) { return ""; }
    }

    /** Web UI pushes its whole settings / metadata state here on every save. */
    @JavascriptInterface
    public void state(String json) {
        try {
            /* 文档类型 / nomedia 这类会影响扫描结果的设置由网页层整包提交，
               写完必须让悬浮球扇区立刻重取数据。先记下旧值，落盘后比较。 */
            JSONObject before = Prefs.settings();
            String docBefore = before == null ? "" : before.optString("galleryDocTypes", "");
            boolean nomBefore = before != null && before.optBoolean("galleryNomedia", false);
            /* 配色变了，正在显示的悬浮球也要立即重画（drawFloatLogo 每次 onDraw
               都读 Prefs.paletteLogo，但球静止时没有 onDraw，这里主动 invalidate）。 */
            String palBefore = before == null ? "" : before.optString("palette", "");
            Prefs.setUiState(mCtx, json);
            JSONObject afterS = Prefs.settings();
            String palAfter = afterS == null ? "" : afterS.optString("palette", "");
            Prefs.applyPause(mCtx);
            CleanupScheduler.schedule(mCtx);
            /* 改了 SyncClipboard 开关 / 地址 / 间隔，轮询要立刻重排；
               常驻通知栏开关变化后立刻拉起或停掉前台服务。 */
            SyncClipboard.configure(mCtx);
            QuickService.sync(mCtx);
            /* 刚打开常驻通知栏时立刻申请通知权限，不必等下次回到应用。 */
            mActivity.runOnUiThread(mActivity::ensureNotifPermission);
            mActivity.applySecure();
            mActivity.applyRecents();
            JSONObject s = new JSONObject(json);
            Store store = Store.get(mCtx);
            syncMap(s.optJSONObject("starred"), "starred", store);
            syncMap(s.optJSONObject("tags"), "tags", store);
            syncMap(s.optJSONObject("notes"), "notes", store);
            JSONArray deleted = s.optJSONArray("deleted");
            if (deleted != null) for (int i = 0; i < deleted.length(); i++) {
                long id = num(deleted.optString(i), "db");
                if (id > 0) store.deleteEvent(id);
            }
        } catch (Throwable t) { android.util.Log.w("RewindBridge", "state: " + t); }
    }

    private void syncMap(JSONObject map, String kind, Store store) {
        if (map == null) return;
        java.util.Iterator<String> it = map.keys();
        while (it.hasNext()) {
            String k = it.next();
            long id = num(k, "db");
            if (id <= 0) continue;
            try {
                if ("starred".equals(kind)) store.setStar(id, map.optBoolean(k));
                else if ("tags".equals(kind)) store.setTags(id, map.optJSONArray(k));
                else if ("notes".equals(kind)) store.setNote(id, map.optString(k, ""));
            } catch (Throwable ignored) { }
        }
    }

    /* -------------------------------------------------------------- write */

    @JavascriptInterface
    public String action(String name, String args) {
        try {
            if (!allowedAction(name))
                return fail("此功能在本版本中不提供");
            JSONObject a = args == null ? new JSONObject() : new JSONObject(args);
            String res = dispatch(name, a);
            maybeLanSync(name);
            return res;
        } catch (Throwable t) {
            return fail(t.getMessage() == null ? "操作失败" : t.getMessage());
        }
    }

    /** 只开放「时光轴 / 通知笺 / 摘要集 / 应用管理 / 洞察 / 关于」相关的底层能力。 */
    private static boolean allowedAction(String n) {
        if (n == null) return false;
        if (n.startsWith("clip.") || n.startsWith("record.") || n.startsWith("snippet.") || n.startsWith("notify.")
                || n.startsWith("sc.") || n.startsWith("shizuku.") || n.startsWith("app.") || n.startsWith("apps.") || n.startsWith("auth.")
                || n.startsWith("lock.") || n.startsWith("cleanup.") || n.startsWith("log."))
            return true;
        switch (n) {
            case "vault.clearPin": case "data.clearAll": case "cache.clear":
            case "export": case "import": case "import.text": case "clip.copy":
            case "share.text":
            case "image.saveAsset": case "open.url": case "status":
                return true;
            default:
                return false;
        }
    }



    /** Only the category that actually changed is eligible for auto-push.
     *  Send / Receive remain permission switches; LanSync applies each device's
     *  per-item auto flag and direction before sending anything. */
    private void maybeLanSync(String name) { }

    private static String catsOf(String n) {
        if (n == null) return null;
        if (n.equals("clip.autoRead") || n.equals("clip.readCurrent")
                || n.equals("clip.copy") || n.equals("vault.reveal")
                || n.equals("notify.restore") || n.equals("share.text")
                || n.equals("status") || n.startsWith("portal.") || n.startsWith("lan.")
                || n.startsWith("device.") || n.startsWith("auth.") || n.startsWith("log.")
                || n.startsWith("image.") || n.startsWith("lock.") || n.equals("finish")) return null;
        if (n.startsWith("record.")) return "timeline,starred";
        if (n.startsWith("clip.")) return "clipboard";
        if (n.startsWith("snippet.")) return "snippets";
        if (n.startsWith("vault.")) return "vault";
        if (n.startsWith("notify.")) return "notifications";
        /* 书签簿以前没有分类映射，网页里增删改书签根本不会触发同步。 */
        if (n.startsWith("bm.")) return "bookmarks";
        if (n.equals("data.clearAll")) return "timeline,clipboard,starred,snippets,vault,notifications,bookmarks";
        if (n.equals("import") || n.equals("import.text") || n.equals("cleanup.run")) return "";
        return null;
    }

    private String dispatch(String name, JSONObject a) throws Exception {
        Store s = Store.get(mCtx);
        switch (name) {
            /* ---- timeline ---- */
            case "record.star": {
                long id = num(a.optString("id"), "db");
                if (id > 0) s.setStar(id, a.optBoolean("on"));
                return ok();
            }
            case "record.tags": {
                long id = num(a.optString("id"), "db");
                if (id > 0) s.setTags(id, a.optJSONArray("tags"));
                return ok();
            }
            case "record.note": {
                long id = num(a.optString("id"), "db");
                if (id > 0) s.setNote(id, a.optString("note", ""));
                return ok();
            }
            case "record.delete": {
                long id = num(a.optString("id"), "db");
                if (id > 0) s.deleteEvent(id);
                return ok();
            }
            case "record.deleteMany": s.deleteEvents(a.optJSONArray("ids")); return ok();
            case "record.clear":
                /* 收藏记录不参与清空，除非先取消收藏。 */
                s.clearEventsKeepStarred();
                return ok();
            case "record.toSnippets": {
                JSONArray ids = a.optJSONArray("ids");
                if (ids != null) for (int i = 0; i < ids.length(); i++) {
                    String t = eventText(s, num(ids.optString(i), "db"));
                    if (!t.isEmpty()) s.addSnippet(t, "收集");
                }
                return ok();
            }

            /* ---- clipboard ---- */
            case "clip.copy": return setClipboard(a.optString("text", ""));
            /* 剪切板多选「合并分享」：拼好的文本交给系统分享面板。 */
            case "share.text": {
                String text = a.optString("text", "");
                if (text.isEmpty()) return fail("没有可分享的内容");
                mActivity.runOnUiThread(() -> mActivity.shareText(text, "分享剪切板内容"));
                return ok("正在打开分享");
            }
            case "clip.readCurrent": {
                String before = s.payload(mCtx);
                StenographerService.captureClipboardNow(mCtx);
                return before.equals(s.payload(mCtx)) ? fail("剪切板没有新内容，或系统限制了后台读取")
                        : ok("已保存剪切板内容");
            }
            case "clip.deleteMany": {
                JSONArray ids = a.optJSONArray("ids");
                int n = 0;
                if (ids != null) for (int i = 0; i < ids.length(); i++) {
                    long id = num(ids.optString(i), "c");
                    if (id > 0) { s.deleteClip(id); n++; }
                }
                return ok("已删除 " + n + " 条");
            }
            case "clip.add": {
                String ct = a.optString("text", "");
                long cid = s.addClip(ct, System.currentTimeMillis());
                if (cid > 0 && !ct.trim().isEmpty()) {
                    try { SyncClipboard.onLocalClip(mCtx, ct.trim()); } catch (Throwable ignored) { }
                    try {
                        mCtx.sendBroadcast(new android.content.Intent(
                                StenographerService.ACTION_RECORDS_CHANGED)
                                .putExtra(StenographerService.EXTRA_CATS, "clipboard")
                                .setPackage(mCtx.getPackageName()));
                    } catch (Throwable ignored) { }
                }
                return ok();
            }
            case "clip.open": case "clip.upload": case "clip.download": {
                long cid = num(a.optString("id", ""), "c");
                if (cid <= 0) return fail("剪切板记录不存在");
                String msg = "clip.open".equals(name) ? ClipItems.open(mCtx, cid)
                        : "clip.upload".equals(name) ? ClipItems.upload(mCtx, cid)
                        : ClipItems.download(mCtx, cid);
                if (msg != null && (msg.startsWith("!") || msg.contains("失败")
                        || msg.contains("不在本机") || msg.contains("关着"))) return fail(msg);
                return ok(msg == null || msg.isEmpty() ? "已处理" : msg);
            }
            case "clip.edit": {
                long cid = num(a.optString("id", ""), "c");
                if (cid <= 0) return fail("剪切板记录不存在");
                s.updateClip(cid, a.optString("text", ""));
                return ok("已保存修改");
            }
            case "clip.pin": {
                long id = num(a.optString("id"), "c");
                if (id > 0) s.setClipPin(id, a.optBoolean("on"));
                return ok();
            }
            case "clip.group": {
                long id = num(a.optString("id"), "c");
                if (id <= 0) return fail("剪切板记录不存在");
                s.setClipGroup(id, a.optString("group", ""));
                return ok("已分组");
            }
            case "clip.groupClear": {
                int n = s.clearClipGroup(a.optString("group", ""));
                return ok("已移出分组 " + n + " 条");
            }
            case "clip.delete": {
                long id = num(a.optString("id"), "c");
                if (id > 0) s.deleteClip(id);
                return ok();
            }
            case "clip.clear": return ok("已清空 " + s.clearClips(false) + " 条剪切板记录");
            case "clip.toSnippet": {
                long id = num(a.optString("id"), "c");
                String t = id > 0 ? s.clipText(id) : "";
                if (!t.isEmpty()) s.addSnippet(t, "收集");
                return ok();
            }
            case "snippet.add": s.addSnippet(a.optString("text", ""), a.optString("group", "")); return ok();
            case "snippet.update": {
                long id = num(a.optString("id"), "s");
                if (id > 0) s.updateSnippet(id, a.optString("text", ""), a.optString("group", ""));
                return ok();
            }
            case "snippet.delete": {
                long id = num(a.optString("id"), "s");
                if (id > 0) s.deleteSnippet(id);
                return ok();
            }
            case "snippet.reorder": s.reorderSnippets(a.optJSONArray("ids")); return ok();
            case "snippet.clear": return ok("已删除 " + s.clearSnippets() + " 个片段");
            case "snippet.deleteMany":
                return ok("已删除 " + s.deleteSnippets(a.optJSONArray("ids")) + " 条片段");
            case "snippet.moveMany":
                return ok("已移动 " + s.moveSnippets(a.optJSONArray("ids"), a.optString("group", "")) + " 条片段");

            /* ---- bookmarks（ 书签簿） ---- */
            case "notify.delete": {
                long id = num(a.optString("id"), "n");
                if (id > 0) s.deleteNotification(id);
                return ok();
            }
            case "notify.clear": return ok("已清空 " + s.clearNotifications() + " 条通知");
            case "notify.deleteMany":
                return ok("已删除 " + s.deleteNotifications(a.optJSONArray("ids")) + " 条通知");
            case "notify.read": return ok();
            /* 通知详情里的「打开通知」——直接拉起来源应用（能打开就不必再恢复通知） */
            case "notify.open": {
                long id = num(a.optString("id"), "n");
                if (id <= 0) return fail("通知记录不存在");
                String pkg = a.optString("pkg", "");
                if (pkg.isEmpty()) pkg = s.notificationDetail(id)[2];
                if (pkg == null || pkg.isEmpty()) return fail("无法识别通知来源应用");
                try {
                    Intent li = mCtx.getPackageManager().getLaunchIntentForPackage(pkg);
                    if (li == null) return fail("「" + pkg + "」没有可启动的界面");
                    li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    mCtx.startActivity(li);
                    return ok("已打开应用");
                } catch (Throwable t) {
                    return fail("打开失败：" + t);
                }
            }
            case "notify.restore": {
                long id = num(a.optString("id"), "n");
                if (id <= 0) return fail("通知记录不存在");
                if (!NotifRestore.canPost(mCtx)) {
                    mActivity.runOnUiThread(() -> mActivity.requestPostNotifications(id));
                    return ok("需要通知显示权限，授权后将自动恢复到通知栏");
                }
                NotifRestore.restore(mCtx, id);
                return ok("已恢复到通知栏");
            }
            case "notify.blacklist": {
                long id = num(a.optString("id"), "n");
                String pkg = a.optString("pkg", "");
                if (pkg.isEmpty() && id > 0) pkg = s.notificationDetail(id)[2];
                if (pkg.isEmpty()) pkg = a.optString("app", "");
                if (pkg.isEmpty()) return fail("无法识别通知来源应用");
                Prefs.addNotifyBlacklist(mCtx, pkg, AppCatalog.idFor(pkg));
                return ok("已加入黑名单，此后不再监听该应用通知");
            }
            case "notify.unblacklist": {
                String key = a.optString("key", "");
                if (key.isEmpty()) return fail("参数错误");
                /* 黑名单同时存了包名与应用 id 两个键，解除时两边都要清 */
                Prefs.removeNotifyBlacklist(mCtx, key);
                String pkgKey = AppCatalog.pkgFor(key);
                if (!pkgKey.isEmpty() && !pkgKey.equals(key)) Prefs.removeNotifyBlacklist(mCtx, pkgKey);
                String idKey = AppCatalog.idFor(key);
                if (!idKey.isEmpty() && !idKey.equals(key)) Prefs.removeNotifyBlacklist(mCtx, idKey);
                return ok("已移出黑名单");
            }
            /* 黑名单「从应用中选择」——之前这个入口没有桥方法，点了完全没反应。 */
            case "notify.apps": {
                try {
                    return new JSONObject().put("ok", true)
                            .put("items", AppCatalog.installed(mCtx)).toString();
                } catch (Throwable t) { return ok(); }
            }

            /* ---- SyncClipboard：HTTP 放后台线程，结果由 onAsync 回投网页 ---- */
            case "sc.test": case "sc.pull": case "sc.push": case "sc.sync": {
                final JSONObject scArg = a;
                final String scName = name;
                new Thread(() -> {
                    String r;
                    final boolean[] good = { true };
                    try {
                        r = "sc.test".equals(scName) ? SyncClipboard.test(mCtx, scArg)
                                : "sc.pull".equals(scName) ? SyncClipboard.pull(mCtx, scArg)
                                : "sc.push".equals(scName) ? SyncClipboard.push(mCtx, scArg)
                                : SyncClipboard.syncNow(mCtx, scArg);
                    } catch (Exception e) {
                        good[0] = false;
                        r = e.getMessage() == null ? "操作失败" : e.getMessage();
                    }
                    async(scName, good[0], r);
                }, "rewind-sc-" + name.substring(3)).start();
                return ok("sc.test".equals(name) ? "正在测试连接…"
                        : "sc.pull".equals(name) ? "正在下载远端剪切板…"
                        : "sc.push".equals(name) ? "正在上传本机剪切板…" : "正在同步剪切板…");
            }
            case "sc.status": return SyncClipboard.status(mCtx).toString();
            case "sc.pick": {
                mActivity.runOnUiThread(mActivity::pickScUpload);
                return ok("请选择要上传的图片或文件（可多选）");
            }

            /* ---- maintenance ---- */
            case "data.clearAll": s.clearAll(); return ok();
            /* 设置页「清除缓存」—— 只清 cacheDir，不碰数据库与记录。 */
            case "cache.clear": {
                long freed = Caches.clear(mCtx);
                long left = Caches.size(mCtx);
                try {
                    return new JSONObject().put("ok", true)
                            .put("freed", freed).put("left", left)
                            .put("msg", freed > 0
                                    ? ("已清理 " + Caches.label(freed) + " 缓存")
                                    : "缓存已经是空的")
                            .toString();
                } catch (Throwable t) { return ok("缓存已清理"); }
            }
            case "cleanup.preview": {
                int n = s.cleanupCount(Prefs.retentionDays());
                return new JSONObject().put("ok", true).put("count", n)
                        .put("msg", n > 0 ? "到期 " + n + " 条" : "本机没有到期记录").toString();
            }
            case "cleanup.run": {
                int n = s.cleanup(Prefs.retentionDays(), Prefs.starExempt());
                n += s.enforceMaxCats(mCtx);
                return new JSONObject().put("ok", true).put("count", n).toString();
            }

            /* ---- encrypted backup / WebDAV (passphrase = app-lock PIN) ---- */
            case "export": {
                /* 没设 PIN 时允许明文导出（用户明确要求「不设就不加密」）。
                   BackupWorker 内部按 hasPin / pinBackupReady 决定加密还是明文。 */
                String path = BackupWorker.export(mCtx, null);
                return ok((Prefs.hasPin(mCtx) ? "已用应用锁 PIN 加密导出：" : "已导出（未加密）：") + path);
            }
            case "import": mActivity.pickImport(); return ok("请选择 .rewind 备份，随后输入导出时的 PIN 码解密");
            case "import.text": {
                JSONObject root = new JSONObject(a.optString("text", ""));
                int n = s.importBackup(mCtx, root);
                return ok("已导入 " + n + " 条内容");
            }
            case "lock.setPin": {
                String pin = a.optString("pin", "");
                String old = a.optString("old", "");
                /* 已设 PIN 时修改或清除都必须先验证原 PIN。 */
                if (Prefs.hasPin(mCtx) && !Prefs.checkPin(mCtx, old)) return fail("原 PIN 不正确");
                if (!Prefs.setPin(mCtx, pin, old)) return fail("PIN 必须是 6–8 位数字");
                mActivity.runOnUiThread(() -> mActivity.toast(pin.isEmpty() ? "已清除应用锁 PIN" : "应用锁已启用"));
                return ok();
            }
            case "lock.verify": {
                if (!Prefs.checkPin(mCtx, a.optString("pin", ""))) return fail("PIN 不正确");
                mActivity.runOnUiThread(() -> mActivity.unlocked());
                return ok();
            }
            case "lock.biometric": {
                /* 没有 PIN 就没有可复原的凭据，生物识别无从比对 → 直接拒绝。 */
                if (!Prefs.hasPin(mCtx)) return fail("请先设置应用锁 PIN，再开启生物识别");
                if (!Prefs.biometric()) return fail("请先开启生物识别解锁");
                mActivity.runOnUiThread(() -> mActivity.launchDeviceUnlock());
                return ok("请完成系统验证");
            }
            case "lock.unlocked": {
                mActivity.runOnUiThread(() -> mActivity.unlocked());
                return ok();
            }
            case "auth.permissions": {
                mActivity.runOnUiThread(() -> mActivity.showPermissionDialog());
                return ok();
            }
            /* ---- Shizuku：后台读取剪切板 ---- */
            case "shizuku.status": {
                return ShizukuShell.probe(mCtx).put("ok", true).toString();
            }
            case "shizuku.open": {
                if (!ShizukuShell.installed(mCtx)) return fail("还没装 Shizuku，点「去下载」先安装");
                mActivity.runOnUiThread(() -> ShizukuShell.openApp(mCtx));
                return ok("已打开 Shizuku，点「启动」后再回来授权");
            }
            case "shizuku.request": {
                if (!ShizukuShell.installed(mCtx)) {
                    mActivity.runOnUiThread(() -> mActivity.openUrl("https://shizuku.rikka.app/download/"));
                    return fail("还没装 Shizuku：已打开下载页，装好并启动服务后再点一次");
                }
                if (!ShizukuShell.alive()) {
                    mActivity.runOnUiThread(() -> ShizukuShell.openApp(mCtx));
                    return fail(ShizukuShell.status(mCtx));
                }
                if (ShizukuShell.granted()) {
                    ClipboardShizuku.start(mCtx);
                    return ok("已经拿到 Shizuku 授权");
                }
                String st = ShizukuShell.status(mCtx);
                if (st != null && st.startsWith("已拒绝授权")) return fail(st);
                mActivity.runOnUiThread(() -> ShizukuShell.request(mActivity, 0));
                return ok("已向 Shizuku 请求授权，请在弹窗里点「允许」");
            }
            case "auth.accessibility": {
                mActivity.runOnUiThread(() -> mActivity.openAccessibility());
                return ok();
            }
            case "auth.notifications": {
                mActivity.runOnUiThread(() -> mActivity.openNotificationAccess());
                return ok();
            }
            case "auth.open": {
                final String kind = a.optString("kind", "appDetails");
                mActivity.runOnUiThread(() -> mActivity.openSystem(kind));
                return ok("正在打开系统设置");
            }
            case "log.save": {
                mActivity.runOnUiThread(() -> mActivity.createLogDocument());
                return ok("请选择日志保存位置");
            }
            case "log.share": {
                final String text = DiagLog.read(mCtx);
                mActivity.runOnUiThread(() -> mActivity.shareText(text, "分享详细日志"));
                return ok("正在打开分享面板");
            }
            case "image.saveAsset": {
                final String assetName = a.optString("name", "reward_qrcode.png");
                mActivity.runOnUiThread(() -> mActivity.saveRewardQr(assetName));
                return ok("正在保存赞赏码到相册");
            }
            case "snippet.removeGroup":
                return ok("已移除分组，片段内容全部保留（"
                        + s.removeSnippetGroup(a.optString("group", "")) + " 条）");
            case "cleanup.categories": {
                return new JSONObject().put("ok", true)
                        .put("categories", Store.get(mCtx).cleanupCategories(mCtx)).toString();
            }
            case "cleanup.selected": {
                int n = Store.get(mCtx).cleanupSelected(mCtx, a.optJSONArray("keys"));
                return new JSONObject().put("ok", true).put("count", n)
                        .put("msg", "已清理 " + n + " 条 / 项").toString();
            }
            case "app.view": {
                Prefs.setLastView(mCtx, a.optString("view", ""));
                return ok();
            }
            /* 下载位置改为系统文件选择器（ACTION_OPEN_DOCUMENT_TREE）。 */
            case "app.pickDir": {
                String which = a.optString("which", "");
                /* 设置页只剩一个「默认下载位置」，映射到聊天与 ADB 两个目录，
                   旧的两个 key 继续兼容。 */
                if (!"download".equals(which) && !"chatDownloadDir".equals(which)
                        && !"adbDownloadDir".equals(which))
                    return fail("未知的下载目录设置");
                mActivity.runOnUiThread(() -> mActivity.pickDownloadDir(which));
                return ok("请在系统文件选择器中选择保存目录");
            }
            /* ---- 藏影阁：默认视频播放器 ---- */
            case "open.url": {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(a.optString("url", "")));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    mCtx.startActivity(i);
                    return ok();
                } catch (Throwable t) {
                    return fail("无法打开链接");
                }
            }
            /* ---- 应用管理 ---- */
            case "apps.available": {
                return new JSONObject().put("ok", true)
                        .put("apps", AppCatalog.installed(mCtx)).toString();
            }
            case "apps.add": {
                String pkg = a.optString("pkg", "").trim();
                if (pkg.isEmpty()) return fail("请输入包名");
                if (pkg.indexOf('.') < 0) return fail("包名应形如 com.example.app");
                /* 卸载重装过的应用旧图标缓存是空的，先丢掉再解析 */
                AppCatalog.forget(pkg);
                String key = Prefs.addManagedApp(mCtx, pkg);
                boolean ins = AppCatalog.installed(mCtx, key);
                return new JSONObject().put("ok", true)
                        .put("id", AppCatalog.idFor(key)).put("pkg", key)
                        .put("installed", ins)
                        .put("msg", ins ? ("已加入管理列表：" + key)
                                : ("已加入，但这台手机当前没装 " + key + "，图标与名称等装好后自动补上"))
                        .toString();
            }
            case "apps.remove": {
                Prefs.removeManagedApp(mCtx, a.optString("id", ""));
                return ok();
            }
            case "vault.clearPin": {
                String old = a.optString("old", "");
                if (Prefs.hasPin(mCtx) && !Prefs.checkPin(mCtx, old)) return fail("原 PIN 不正确");
                Prefs.setPin(mCtx, "", old);
                return ok("已清除应用锁 PIN");
            }
            /*  起不再随包分发 Google adb 可执行文件；终端走纯 ADB 协议。 */
            case "status": return status();
            case "finish": {
                mActivity.runOnUiThread(() -> mActivity.finish());
                return ok();
            }
            default: return ok();
        }
    }

    private String setClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) mCtx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return fail("剪切板不可用");
            cm.setPrimaryClip(ClipData.newPlainText("拾光机", text == null ? "" : text));
            return ok();
        } catch (Throwable t) { return fail("复制失败"); }
    }

    private String eventText(Store s, long id) {
        if (id <= 0) return "";
        android.database.Cursor c = s.getReadableDatabase().rawQuery(
                "SELECT text FROM events WHERE _id=?", new String[]{String.valueOf(id)});
        String t = "";
        if (c != null) { if (c.moveToFirst()) t = c.getString(0); c.close(); }
        return t == null ? "" : t;
    }


    /**
     * 抓网站图标。先试常见路径，再解析首页里的 link rel=icon，
     * 转成 data URI 直接存进书签（离线也能显示，不额外发请求）。
     */
    private String fetchFavicon(String pageUrl) {
        java.util.List<String> tries = new java.util.ArrayList<>();
        String host = "";
        try {
            java.net.URL u = new java.net.URL(pageUrl);
            host = u.getProtocol() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
            tries.add(host + "/favicon.ico");
            tries.add(host + "/favicon.png");
            tries.add(host + "/apple-touch-icon.png");
            /* 首页里的 <link rel="...icon..." href="..."> 优先 */
            String html = httpText(pageUrl, 120000);
            if (html != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("(?is)<link[^>]+rel=[\"'][^\"']*icon[^\"']*[\"'][^>]*>")
                        .matcher(html);
                while (m.find()) {
                    java.util.regex.Matcher h = java.util.regex.Pattern
                            .compile("(?is)href=[\"']([^\"']+)[\"']").matcher(m.group());
                    if (h.find()) {
                        String href = h.group(1).trim();
                        if (href.startsWith("//")) href = "https:" + href;
                        else if (href.startsWith("/")) href = host + href;
                        else if (!href.matches("(?i)^https?://.*")) href = host + "/" + href;
                        tries.add(0, href);
                    }
                }
            }
        } catch (Throwable ignored) { }
        for (String t : tries) {
            byte[] b = httpBytes(t, 200 * 1024);
            if (b == null || b.length < 24) continue;
            String mime = imageMime(b);
            if (mime == null) continue;
            String b64 = android.util.Base64.encodeToString(b, android.util.Base64.NO_WRAP);
            return "data:" + mime + ";base64," + b64;
        }
        return null;
    }

    private byte[] httpBytes(String url, int cap) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Rewind)");
            if (c.getResponseCode() != 200) return null;
            java.io.InputStream in = c.getInputStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                int take = Math.min(n, cap - total);
                if (take > 0) { bo.write(buf, 0, take); total += take; }
                if (total >= cap) break;
            }
            in.close();
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private String httpText(String url, int cap) {
        byte[] b = httpBytes(url, cap);
        if (b == null) return null;
        try { return new String(b, StandardCharsets.UTF_8); } catch (Throwable t) { return null; }
    }

    private static String imageMime(byte[] b) {
        if (b.length > 4 && (b[0] & 0xFF) == 0x00 && (b[1] & 0xFF) == 0x00
                && (b[2] & 0xFF) == 0x01 && (b[3] & 0xFF) == 0x00) return "image/x-icon";
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G')
            return "image/png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) return "image/jpeg";
        if (b.length > 4 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') return "image/gif";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
                && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
        return null;
    }

    @JavascriptInterface public void toast(String msg) { mActivity.toast(msg); }
    @JavascriptInterface public void finish() { mActivity.runOnUiThread(() -> mActivity.finish()); }
}

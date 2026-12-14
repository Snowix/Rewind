package app.rewind.tm;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Single source of truth for the native side; mirrors the Web UI state. */
public final class Prefs {
    private static final String FILE = "rewind_native";
    private static final String TAG = "RewindPrefs";

    public static final String K_UI_STATE = "ui_state";
    public static final String K_PIN = "pin_hash";
    public static final String K_PIN_SALT = "pin_salt";
    private static final String K_PIN_BACKUP = "pin_backup_ready";
    public static final String K_LAST_UNLOCK = "last_unlock";
    public static final String K_LAST_BACKGROUND = "last_background";
    public static final String K_LAST_CLIP = "last_clip";
    /** 桌面图标已应用的配色（存 alias 后缀，如 Sand） */
    private static final String K_ICON_PALETTE = "icon_palette";
    private static final String K_ICON_PENDING = "icon_pending";

    private static volatile JSONObject sUi = new JSONObject();
    private static volatile JSONObject sSettings = new JSONObject();

    private Prefs() {}

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static synchronized void setUiState(Context c, String json) {
        if (json == null) return;
        /* 配色风格变了就要换桌面图标。旧值必须在 parse() 之前取，
           parse 之后 sSettings 已经指向新对象了。 */
        String oldPalette = sSettings.optString("palette", "");
        /* 「同步替换应用图标」开关的旧值，也要在 parse() 之前取 ——
           否则分不清「换配色」和「刚把开关打开」这两种都要立刻同步的情况。 */
        boolean oldIconSync = sSettings.optBoolean("paletteIcon", false);
        // Never persist credentials in plain SharedPreferences: peel them off
        // into the encrypted store before the UI state is written to disk.
        try {
            JSONObject o = new JSONObject(json);
            JSONObject s = o.optJSONObject("settings");
            if (s == null) { s = new JSONObject(); o.put("settings", s); }
            if (s.has("backupPassword")) s.remove("backupPassword"); // 旧版独立口令已废弃
            if (s.has("webdavPass")) {
                setSecret(c, "webdav_pass", s.optString("webdavPass", ""));
                s.remove("webdavPass");
            }
            /* SyncClipboard 密码同样不落明文设置。 */
            if (s.has("scPass")) {
                setSecret(c, "sync_clipboard_pass", s.optString("scPass", ""));
                s.remove("scPass");
            }
            /* 网页层只认识自己定义过的设置键，原生侧单独写进 settings 的键
               （忽略列表等）在网页任意一次 save() 时都会被整包覆盖掉 —— 表现就是
               「切换贴图样式后忽略列表被清空」。这里把这类原生自有键原样搬回去。 */
            for (String k : NATIVE_KEYS) {
                if (!s.has(k) && sSettings.has(k)) s.put(k, sSettings.opt(k));
            }
            json = o.toString();
        } catch (Exception ignored) { }
        sp(c).edit().putString(K_UI_STATE, json).apply();
        parse(json);
        String newPalette = sSettings.optString("palette", "");
        boolean newIconSync = sSettings.optBoolean("paletteIcon", false);
        boolean paletteChanged = newPalette.length() > 0 && !newPalette.equals(oldPalette);
        /* 关闭开关时换配色不碰桌面；重新打开开关要补一次同步，否则图标会停在关闭期间那套。 */
        if (newPalette.length() > 0 && newIconSync && (paletteChanged || !oldIconSync)) {
            try { IconSwitch.apply(c, newPalette); } catch (Throwable ignored) { }
        }
    }

    /** 上一次真正应用到桌面的图标配色（alias 后缀已写入 IconSwitch 的 MAP 对应值）。 */
    public static String iconPalette(Context c) {
        return sp(c).getString(K_ICON_PALETTE, "");
    }

    public static void setIconPalette(Context c, String cap) {
        sp(c).edit().putString(K_ICON_PALETTE, cap == null ? "" : cap).apply();
    }

    /** 换图标时不能在前台关掉的旧 alias（当前任务入口），离开应用后再补关。 */
    public static String iconPending(Context c) {
        return sp(c).getString(K_ICON_PENDING, "");
    }

    public static void setIconPending(Context c, String cap) {
        sp(c).edit().putString(K_ICON_PENDING, cap == null ? "" : cap).apply();
    }

    /** 只由原生写入的设置键：网页层整包保存时不得丢失（否则改一次贴图样式
        就会把忽略列表、悬浮球自定义图标等原生设置一起清空）。 */
    private static final String[] NATIVE_KEYS = {
            "gallery_ignore", "gallery_white", "gallery_white_on",
            "floatBubbleStyle", "floatBubbleImage", "floatBubbleFolder",
            "floatBubbleLoop", "floatBubbleGifRepeat",
            "floatTap1", "floatTap2", "floatDownShort", "floatDownLong", "floatUp", "floatUpLong",
            "floatSideShort", "floatSideLong", "floatHold",
            "floatGfoldUp", "floatGfoldDown",
            "autoConfirmShot",
            "floatMode", "floatSize", "floatIdleSec", "floatIdleAlpha",
            "floatImageStyle", "floatHideNotif",
            "videoPlayerPkg", "videoPlayerAct",
            "shareOn", "shareDir", "webAdminOn",
            "notifAct1", "notifAct2",
            "webConfirm", "webCast",
            "downloadDir", "chatDownloadDir", "adbDownloadDir",
            "fanRingDp", "fanContentDp", "fanRingRatio", "fanContentRatio"
    };

    public static synchronized void reload(Context c) {
        String raw = sp(c).getString(K_UI_STATE, null);
        if (raw != null) parse(raw);
    }

    private static void parse(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            sUi = o;
            sSettings = o.optJSONObject("settings") != null ? o.optJSONObject("settings") : new JSONObject();
        } catch (Exception e) {
            Log.w(TAG, "bad ui state, keeping defaults");
        }
    }

    public static JSONObject ui() { return sUi; }
    public static JSONObject settings() { return sSettings; }

    /* 书签簿的 AI 配置（OpenAI 兼容接口）。 */
    public static String setting(String k, String d) { return s(k, d); }
    public static boolean settingOn(String k, boolean d) {
        Object v = sSettings.opt(k);
        if (v == null) return d;
        return sSettings.optBoolean(k, d);
    }

    private static boolean b(String k, boolean d) { return sSettings.optBoolean(k, d); }
    private static String s(String k, String d) {
        String v = sSettings.optString(k, d);
        return v == null || "null".equals(v) ? d : v;
    }
    private static int i(String k, int d) {
        try { return Integer.parseInt(s(k, String.valueOf(d))); } catch (Exception e) { return d; }
    }

    /** Encrypted-at-rest preferences (backup passphrase, WebDAV credentials). */
    public static String secret(Context c, String key) {
        String raw = sp(c).getString("sec_" + key, "");
        if (raw.isEmpty()) return "";
        try { return Crypto.decryptLocal(c, raw); } catch (Exception e) { return ""; }
    }
    public static void setSecret(Context c, String key, String value) {
        try { sp(c).edit().putString("sec_" + key, value.isEmpty() ? "" : Crypto.encryptLocal(c, value)).apply(); }
        catch (Exception e) { Log.w(TAG, "secret store failed"); }
    }

    /* ----------------------------------------------------------- capture */
    public static boolean enabled(Context c) {
        if (!b("enabled", true)) return false;
        long until = sp(c).getLong("pause_until", 0L);
        return until == 0L || System.currentTimeMillis() >= until;
    }

    public static void applyPause(Context c) {
        String p = s("pause", "never");
        SharedPreferences pref = sp(c);
        if (p.equals(pref.getString("pause_value", ""))) return;
        pref.edit().putString("pause_value", p).apply();
        long until = 0L, now = System.currentTimeMillis();
        if ("15m".equals(p)) until = now + 15L * 60_000;
        else if ("1h".equals(p)) until = now + 60L * 60_000;
        else if ("tomorrow".equals(p)) {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            cal.add(java.util.Calendar.DAY_OF_YEAR, 1);
            cal.set(java.util.Calendar.HOUR_OF_DAY, 8);
            cal.set(java.util.Calendar.MINUTE, 0);
            cal.set(java.util.Calendar.SECOND, 0);
            until = cal.getTimeInMillis();
        }
        sp(c).edit().putLong("pause_until", until).apply();
    }

    public static boolean paused(Context c) { return sp(c).getLong("pause_until", 0L) > System.currentTimeMillis(); }
    public static String scope() { return s("scope", "all"); }
    /** 连续编辑合并窗口可自定义秒数，默认 10 秒，0 表示不合并。 */
    public static int mergeWindowMs() {
        int sec = i("mergeWindow", 10);
        if (sec < 0) sec = 0;
        if (sec > 600) sec = 600;
        return sec * 1000;
    }
    public static int minLength() { return i("minLength", 2); }
    public static boolean dedupe() { return b("dedupe", true); }
    public static boolean ignorePassword() { return b("ignorePassword", true); }
    public static boolean clipboardRecord() { return b("clipboardRecord", true); }
    public static boolean notificationCapture() { return b("notificationCapture", true); }
    public static boolean dataMinimization() { return b("dataMinimization", true); }
    public static boolean debugLog() { return b("debugLog", false); }
    public static boolean verboseLog() { return b("verboseLog", false) || b("debugLog", false); }

    public static boolean accWasEnabled(Context c) { return sp(c).getBoolean("acc_was_enabled", false); }
    public static void markAccEnabled(Context c, boolean on) {
        sp(c).edit().putBoolean("acc_was_enabled", on).apply();
    }

    public static String[] sensitiveWords() {
        String raw = s("sensitiveWords", "");
        if (raw.trim().isEmpty()) return new String[0];
        return raw.split("[,，;；\\s]+");
    }

    public static Set<String> ignoredApps() {
        Set<String> out = new HashSet<>();
        JSONObject rules = sUi.optJSONObject("appRules");
        if (rules != null) {
            java.util.Iterator<String> it = rules.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("ignore".equals(rules.optString(k))) out.add(k);
            }
        }
        return out;
    }

    public static Set<String> whitelist() {
        Set<String> out = new HashSet<>();
        JSONArray a = sUi.optJSONArray("whitelist");
        if (a != null) for (int j = 0; j < a.length(); j++) out.add(a.optString(j));
        return out;
    }

    /* ------------------------------------------------------------ privacy */
    public static boolean secureScreen() { return b("secureScreen", true); }
    public static boolean appLock() { return b("appLock", false); }
    public static boolean biometric() { return b("biometric", false); }
    public static int autoLockMin() { return i("autoLock", 5); }
    public static boolean vaultHidden() { return b("vaultLock", true); }

    public static boolean hasPin(Context c) { return !sp(c).getString(K_PIN, "").isEmpty(); }

    /** 设置 / 修改 / 清除 PIN 一律要求原 PIN；首次设置（尚无 PIN）才免验证。 */
    public static boolean setPin(Context c, String pin, String oldPin) {
        if (hasPin(c) && !checkPin(c, oldPin)) return false;
        return applyPin(c, pin);
    }

    private static boolean applyPin(Context c, String pin) {
        SharedPreferences p = sp(c);
        if (pin == null || pin.isEmpty()) {
            p.edit().remove(K_PIN).remove(K_PIN_SALT).putBoolean(K_PIN_BACKUP, false).apply();
            setSecret(c, "backup_pass", "");
            return true;
        }
        if (!pin.matches("\\d{6,8}")) return false;
        String salt = Long.toHexString(System.currentTimeMillis())
                + Integer.toHexString((int) (Math.random() * 0x7fffffff));
        p.edit().putString(K_PIN_SALT, salt).putString(K_PIN, sha256(salt + ":" + pin))
                .putBoolean(K_PIN_BACKUP, true).apply();
        // 加密备份直接以 PIN 码派生密钥；原文只写入加密偏好，不落明文。
        setSecret(c, "backup_pass", pin);
        markUnlocked(c);
        return true;
    }

    /** 旧版本可能只有 PIN 哈希而没有可复原的口令，此时必须重设 PIN 才能导出。 */
    public static boolean pinBackupReady(Context c) {
        return sp(c).getBoolean(K_PIN_BACKUP, false) && hasPin(c)
                && !secret(c, "backup_pass").isEmpty();
    }

    public static boolean checkPin(Context c, String pin) {
        SharedPreferences p = sp(c);
        String hash = p.getString(K_PIN, "");
        if (hash.isEmpty() || pin == null) return false;
        return hash.equals(sha256(p.getString(K_PIN_SALT, "") + ":" + pin));
    }

    private static String sha256(String v) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(v.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    public static void markUnlocked(Context c) {
        sp(c).edit().putLong(K_LAST_UNLOCK, System.currentTimeMillis())
                .remove(K_LAST_BACKGROUND).apply();
    }
    public static void markBackground(Context c) {
        sp(c).edit().putLong(K_LAST_BACKGROUND, System.currentTimeMillis()).apply();
    }
    public static boolean needsUnlock(Context c) {
        if (!appLock() || !hasPin(c)) return false;
        long bg = sp(c).getLong(K_LAST_BACKGROUND, 0L);
        if (bg <= 0L) return sp(c).getLong(K_LAST_UNLOCK, 0L) == 0L;
        int min = autoLockMin();
        /* 「立即」= 只要退到过后台就必须验证，不再有 1 秒宽限窗口。 */
        if (min <= 0) return true;
        return System.currentTimeMillis() - bg > min * 60_000L;
    }

    /** 生物识别只有在已经设置 PIN 时才具备意义（PIN 是唯一可复原的凭据）。 */
    public static boolean biometricReady(Context c) { return biometric() && hasPin(c); }

    /* ------------------------------------------------------------ storage */
    public static int retentionDays() { return i("retention", 30); }
    public static int maxRecords() { return i("maxRecords", 1000); }
    public static int maxRecordsClips() { return i("maxRecordsClips", 500); }
    public static int maxRecordsNotifs() { return i("maxRecordsNotifs", 500); }
    public static boolean starExempt() { return true; } // 拾光库 / 片段 / 密码库 恒豁免
    /* 清理不再让用户指定精确执行时间：系统在后台不精确时段按天判定，
       用户只需设置「保留时长」天数与各类最大记录数。 */
    public static boolean cleanupEnabled() {
        return retentionDays() > 0 || maxRecords() > 0
                || maxRecordsClips() > 0 || maxRecordsNotifs() > 0;
    }

    /* 聊天附件与 ADB 下载各自的子目录；留空用默认值。
        修复：这两个键以前只写在 settings JSON 里，Web 层每次 save() 都会把
       整个 settings 覆盖掉（前端没有这两个键），于是「自定义下载位置」永远失效、
       文件一直落在 Download/Rewind。现在真实路径单独存在 SharedPreferences，
       settings 只用于设置页显示。 */
    private static final String K_DL_DIR = "download_dir_path";

    /** 用户在系统文件选择器里选中的绝对路径（/storage/emulated/0/xxx）；空表示用默认。 */
    public static String downloadDirPath(Context c) {
        String v = sp(c).getString(K_DL_DIR, "");
        return v == null ? "" : v.trim();
    }

    public static void setDownloadDirPath(Context c, String abs, String label) {
        sp(c).edit().putString(K_DL_DIR, abs == null ? "" : abs.trim()).apply();
        setSetting(c, "downloadDir", label == null ? "" : label);
        setSetting(c, "chatDownloadDir", label == null ? "" : label);
        setSetting(c, "adbDownloadDir", label == null ? "" : label);
    }

    public static String chatDownloadDir(Context c) {
        String v = s("chatDownloadDir", "");
        if (v == null || v.trim().isEmpty()) v = "Rewind/Chat";
        return v.trim();
    }

    public static String adbDownloadDir(Context c) {
        String v = s("adbDownloadDir", "");
        if (v == null || v.trim().isEmpty()) v = "Rewind/ADB";
        return v.trim();
    }

    /* WebView 被系统回收时，由原生层记住最后所在页面作为 localStorage 的兜底。 */
    public static String lastView(Context c) { return s("rw_last_view", ""); }
    public static void setLastView(Context c, String v) {
        if (v == null || v.isEmpty()) return;
        sp(c).edit().putString("rw_last_view", v).apply();
    }

    /* ------------------------------------------------------------- backup */
    public static boolean autoBackup() { return b("autoBackup", false); }
    public static boolean webdavEnabled() { return b("webdavEnable", false); }
    public static String webdavUrl() { return s("webdavUrl", ""); }
    public static String webdavUser() { return s("webdavUser", ""); }
    public static String webdavPass(Context c) { return secret(c, "webdav_pass"); }
    public static void setWebdavPass(Context c, String v) { setSecret(c, "webdav_pass", v); }
    /* SyncClipboard 服务器密码，与 WebDAV 一样走加密偏好。 */
    public static String syncClipboardPass(Context c) { return secret(c, "sync_clipboard_pass"); }
    public static void setSyncClipboardPass(Context c, String v) {
        setSecret(c, "sync_clipboard_pass", v);
    }
    public static String backupPassword(Context c) { return secret(c, "backup_pass"); }
    public static void setBackupPassword(Context c, String v) { setSecret(c, "backup_pass", v); }

    /* -------------------------------------------------- notification blacklist */
    private static final String K_NOTIFY_BL = "notify_blacklist";

    public static Set<String> notifyBlacklist(Context c) {
        Set<String> raw = sp(c).getStringSet(K_NOTIFY_BL, null);
        return raw == null ? new HashSet<>() : new HashSet<>(raw);
    }

    public static void addNotifyBlacklist(Context c, String pkg, String id) {
        Set<String> s = notifyBlacklist(c);
        if (pkg != null && !pkg.isEmpty()) s.add(pkg);
        if (id != null && !id.isEmpty() && !id.equals(pkg)) s.add(id);
        sp(c).edit().putStringSet(K_NOTIFY_BL, s).apply();
    }

    public static void removeNotifyBlacklist(Context c, String key) {
        Set<String> s = notifyBlacklist(c);
        s.remove(key);
        sp(c).edit().putStringSet(K_NOTIFY_BL, s).apply();
    }

    public static boolean isNotifyBlocked(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        Set<String> s = notifyBlacklist(c);
        return s.contains(pkg) || s.contains(AppCatalog.idFor(pkg));
    }

    public static JSONArray notifyBlacklistJson(Context c) {
        List<String> l = new ArrayList<>(notifyBlacklist(c));
        Collections.sort(l);
        JSONArray a = new JSONArray();
        for (String s : l) a.put(s);
        return a;
    }

    /* --------------------------------------------- system integration */
    public static boolean hideFromRecents() { return b("hideFromRecents", false); }
    public static boolean persistentNotification() { return b("persistentNotification", false); }
    /** 通知栏两个可自定义的功能按钮。fill / sync / ball / share / admin。 */
    public static String notifAct1() { return s("notifAct1", "fill"); }
    public static String notifAct2() { return s("notifAct2", "sync"); }
    public static void setNotifActs(Context c, String a1, String a2) {
        setSetting(c, "notifAct1", a1 == null || a1.isEmpty() ? "fill" : a1);
        setSetting(c, "notifAct2", a2 == null || a2.isEmpty() ? "sync" : a2);
    }
    /* 设置里已移除「通知栏账号填充」开关，账号填充恒为开启。 */
    public static boolean autoFillEnabled() { return true; }
    public static boolean captureSetting() { return b("enabled", true); }

    /** 修改单个设置项并持久化（供通知栏的采集快捷开关使用）。 */
    public static synchronized void setSetting(Context c, String key, Object value) {
        try {
            JSONObject o = new JSONObject(sUi.toString());
            JSONObject s = o.optJSONObject("settings");
            if (s == null) { s = new JSONObject(); o.put("settings", s); }
            s.put(key, value);
            String json = o.toString();
            sp(c).edit().putString(K_UI_STATE, json).apply();
            parse(json);
        } catch (Exception e) { Log.w(TAG, "setSetting: " + e); }
    }

    /* --------------------------------------------- 接收内容动作（） */
    /** 收到对端剪切板内容后是否写入本机系统剪切板。 */
    public static boolean recvClipCopy() { return b("recvClipCopy", true); }
    /** 软件在后台时，传送门收到文字消息是否弹系统通知。 */
    public static boolean recvChatNotify() { return b("recvChatNotify", true); }
    /** 软件在后台时，传送门收到图片 / 文件 / 应用是否弹系统通知。 */
    public static boolean recvFileNotify() { return b("recvFileNotify", true); }

    /* --------------------------------------- 藏影阁悬浮窗（） */
    /** 局域网分享 —— 分享目录（SAF tree）、显示名与开关。 */
    public static boolean shareEnabled() { return b("shareOn", false); }
    public static String shareDirUri(Context c) {
        return sp(c).getString("share_dir_uri", "");
    }
    /** 分享目录的显示名（取路径末段），用于设置页与分享网页的标题。 */
    public static String shareDirLabel(Context c) {
        String v = sp(c).getString("share_dir_label", "");
        if (v.isEmpty()) v = s("shareDir", "");
        if (!v.isEmpty()) {
            int i = Math.max(v.lastIndexOf('/'), v.lastIndexOf(':'));
            if (i >= 0 && i + 1 < v.length()) v = v.substring(i + 1);
        }
        return v.isEmpty() ? "分享目录" : v;
    }
    public static void setShareDir(Context c, String uri, String label) {
        sp(c).edit().putString("share_dir_uri", uri == null ? "" : uri)
                .putString("share_dir_label", label == null ? "" : label).apply();
        setSetting(c, "shareDir", label == null ? "" : label);
    }
    public static void setShareEnabled(Context c, boolean on) {
        setSetting(c, "shareOn", Boolean.valueOf(on));
    }

    /** 藏影阁「文档」分类默认收录的扩展名。 */
    public static final String[] DEFAULT_DOC_EXT = {
            "doc", "docx", "txt", "pdf", "wps", "xls", "xlsx", "csv",
            "ppt", "pptx", "epub", "zip", "7z", "rar", "md" };

    /**
     * 设置项「悬浮球文档类型展示」—— 用户在设置里用逗号 / 空格 / 顿号
     * 分隔填写的扩展名，决定悬浮球「文档」分类收录哪些文件。
     * 未填写时用 {@link #DEFAULT_DOC_EXT}；填了就完全按用户给的来。
     */
    public static Set<String> docTypes() {
        String raw = s("galleryDocTypes", "");
        Set<String> out = new LinkedHashSet<>();
        String[] parts = raw.split("[,，;；、\\s]+");
        for (String p : parts) {
            String v = p == null ? "" : p.trim().toLowerCase(Locale.US);
            if (v.isEmpty()) continue;
            if (v.startsWith(".")) v = v.substring(1);
            if (v.isEmpty() || v.length() > 16) continue;
            out.add(v);
        }
        if (out.isEmpty()) {
            for (String d : DEFAULT_DOC_EXT) out.add(d);
        }
        return out;
    }

    /** 功能扇区（内圈）与内容扇区（外圈）的**环宽**，单位 dp —— 绝对宽度，
        不再乘悬浮球大小比例。以前用百分比，球一调大扇区跟着胀，装不下就把 180° 收窄，
        用户看到的就是「扇形变形、不再是半圆」。
        旧版本存的是 60%–160% 的比例（fanRingRatio / fanContentRatio），这里折算出 dp。 */
    public static int fanRingDp() {
        int v = i("fanRingDp", -1);
        if (v > 0) return Math.max(30, Math.min(160, v));
        int pct = i("fanRingRatio", 100);
        pct = Math.max(60, Math.min(160, pct));
        return Math.max(30, Math.min(160, Math.round(52f * pct / 100f)));
    }

    public static int fanContentDp() {
        int v = i("fanContentDp", -1);
        if (v > 0) return Math.max(50, Math.min(280, v));
        int pct = i("fanContentRatio", 100);
        pct = Math.max(60, Math.min(160, pct));
        return Math.max(50, Math.min(280, Math.round(92f * pct / 100f)));
    }

    public static void setFanRingDp(Context c, int dp) {
        setSetting(c, "fanRingDp", String.valueOf(Math.max(30, Math.min(160, dp))));
    }

    public static void setFanContentDp(Context c, int dp) {
        setSetting(c, "fanContentDp", String.valueOf(Math.max(50, Math.min(280, dp))));
    }

    /* ------------------------------------------- 局域网分享（ 改版） */
    private static final String K_SHARE_ITEMS = "share_items";
    private static final String K_SHARE_PASS = "share_pass_hash";
    private static final String K_SHARE_SALT = "share_pass_salt";

    /** 分享清单：[{id,kind:file|dir|app,uri,name,mime,size,pkg}]。 */
    public static synchronized JSONArray shareItems(Context c) {
        try { return new JSONArray(sp(c).getString(K_SHARE_ITEMS, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setShareItems(Context c, JSONArray a) {
        sp(c).edit().putString(K_SHARE_ITEMS, a == null ? "[]" : a.toString()).apply();
    }

    public static boolean shareHasPass(Context c) {
        return !sp(c).getString(K_SHARE_PASS, "").isEmpty();
    }

    public static boolean checkSharePass(Context c, String pass) {
        String hash = sp(c).getString(K_SHARE_PASS, "");
        if (hash.isEmpty()) return true;
        if (pass == null) return false;
        return hash.equals(sha256(sp(c).getString(K_SHARE_SALT, "") + ":" + pass));
    }

    /** 空字符串 = 取消密码。 */
    public static void setSharePass(Context c, String pass) {
        if (pass == null || pass.isEmpty()) {
            sp(c).edit().remove(K_SHARE_PASS).remove(K_SHARE_SALT).apply();
            return;
        }
        String salt = Long.toHexString(System.currentTimeMillis());
        sp(c).edit().putString(K_SHARE_SALT, salt)
                .putString(K_SHARE_PASS, sha256(salt + ":" + pass)).apply();
    }

    /** 分享页的会话令牌：同一台设备刷新页面不用重新输密码。 */
    public static String shareToken(Context c) {
        String hash = sp(c).getString(K_SHARE_PASS, "");
        return hash.isEmpty() ? "open" : sha256(hash + ":session");
    }

    /* ------------------------------------------------ 网页管理密码（独立） */
    /**
     * 网页管理的「管理密码」与局域网分享的「访问密码」彻底分开。
     * 之前复用 sharePass，导致网页端提示「输入局域网分享的访问密码」，
     * 改一个另一个也跟着变 —— 两个功能的暴露面完全不同，不能共用。
     */
    public static final String K_WEB_PASS = "web_pass";
    private static final String K_WEB_SALT = "web_salt";

    public static boolean webHasPass(Context c) {
        return !sp(c).getString(K_WEB_PASS, "").isEmpty();
    }

    public static boolean checkWebPass(Context c, String pass) {
        String hash = sp(c).getString(K_WEB_PASS, "");
        if (hash.isEmpty()) return true;
        if (pass == null) return false;
        return hash.equals(sha256(sp(c).getString(K_WEB_SALT, "") + ":" + pass));
    }

    /** 空字符串 = 取消密码。 */
    public static void setWebPass(Context c, String pass) {
        if (pass == null || pass.isEmpty()) {
            sp(c).edit().remove(K_WEB_PASS).remove(K_WEB_SALT).apply();
            return;
        }
        String salt = Long.toHexString(System.currentTimeMillis());
        sp(c).edit().putString(K_WEB_SALT, salt)
                .putString(K_WEB_PASS, sha256(salt + ":" + pass)).apply();
    }

    /** 网页管理开关（任意设备浏览器管理本机文件）。 */
    public static boolean webAdminOn() { return b("webAdminOn", false); }
    public static void setWebAdminOn(Context c, boolean on) {
        setSetting(c, "webAdminOn", Boolean.valueOf(on));
    }

    /**
     * 网页登录二次确认 —— 浏览器输对密码后，手机端先收到一条「允许 / 拒绝」，
     * 点了允许才真正发会话 Token。默认关闭（老用户无感），可在手机端打开。
     */
    public static boolean webConfirm() { return b("webConfirm", false); }
    public static void setWebConfirm(Context c, boolean on) {
        setSetting(c, "webConfirm", Boolean.valueOf(on));
    }

    /** 允许网页观看投屏（每帧都是当前屏幕快照，需手机端单独授权一次）。 */
    public static boolean webCast() { return b("webCast", false); }
    public static void setWebCast(Context c, boolean on) {
        setSetting(c, "webCast", Boolean.valueOf(on));
    }

    /* -------------------------------------------------------------- WOL */
    private static final String K_WOL = "wol_devices";

    public static synchronized JSONArray wolDevices(Context c) {
        try { return new JSONArray(sp(c).getString(K_WOL, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setWolDevices(Context c, JSONArray a) {
        sp(c).edit().putString(K_WOL, a == null ? "[]" : a.toString()).apply();
    }

    /* 扫描时拿不到 MAC 的兜底缓存（ip → mac）。很多机型自 Android 10 起
       禁止普通应用读 /proc/net/arp，只能靠「曾经看到过」的 MAC 复用。 */
    private static final String K_WOL_MAC = "wol_mac_cache";

    public static synchronized JSONObject wolMacCache(Context c) {
        try { return new JSONObject(sp(c).getString(K_WOL_MAC, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    public static synchronized void setWolMacCache(Context c, JSONObject o) {
        sp(c).edit().putString(K_WOL_MAC, o == null ? "{}" : o.toString()).apply();
    }

    /* -------------------------------------------------- 网页管理会话（） */
    private static final String K_WEB_SESS = "web_sessions";
    private static final String K_WEB_AUDIT = "web_audit";

    /** {token: 过期时间戳} —— 浏览器配对后颁发，退出全部设备时清空。 */
    public static synchronized JSONObject webSessions(Context c) {
        try { return new JSONObject(sp(c).getString(K_WEB_SESS, "{}")); }
        catch (Exception e) { return new JSONObject(); }
    }

    public static synchronized void setWebSessions(Context c, JSONObject o) {
        sp(c).edit().putString(K_WEB_SESS, o == null ? "{}" : o.toString()).apply();
    }

    public static synchronized JSONArray webAudit(Context c) {
        try { return new JSONArray(sp(c).getString(K_WEB_AUDIT, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setWebAudit(Context c, JSONArray a) {
        sp(c).edit().putString(K_WEB_AUDIT, a == null ? "[]" : a.toString()).apply();
    }

    /* ------------------------------------------------------ 自动化（） */    private static final String K_AUTO = "auto_tasks";
    private static final String K_AUTO_LOG = "auto_log";
    /* 自动化文件夹（[{id,name,ts}]）。任务里的 folder 字段指向这里的 id。 */
    private static final String K_AUTO_FOLDERS = "auto_folders";

    public static synchronized JSONArray autoFolders(Context c) {
        try { return new JSONArray(sp(c).getString(K_AUTO_FOLDERS, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setAutoFolders(Context c, JSONArray a) {
        sp(c).edit().putString(K_AUTO_FOLDERS, a == null ? "[]" : a.toString()).apply();
    }

    public static synchronized JSONArray autoTasks(Context c) {
        try { return new JSONArray(sp(c).getString(K_AUTO, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setAutoTasks(Context c, JSONArray a) {
        sp(c).edit().putString(K_AUTO, a == null ? "[]" : a.toString()).apply();
    }

    public static synchronized JSONArray autoLog(Context c) {
        try { return new JSONArray(sp(c).getString(K_AUTO_LOG, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized void setAutoLog(Context c, JSONArray a) {
        sp(c).edit().putString(K_AUTO_LOG, a == null ? "[]" : a.toString()).apply();
    }

    /** 尺寸改为百分比，滑杆调节后实时生效。
        基准 56dp → 46dp —— 悬浮球外圈过大，扇形内径同步收小。
        调节范围收敛到 80%–180%（50% 太小、200% 太大）。 */
    public static int floatSizeDp() {
        int pct = i("floatSize", 100);
        if (pct < 80) pct = 80;
        if (pct > 180) pct = 180;
        return Math.round(46f * pct / 100f);
    }
    /**  悬浮球图标：app=拾光机圆形图标 / custom=自定义图片 / folder=文件夹随机。
        「藏影阁图标 / 无图标」两项已移除；老配置里的这两个值一律回落到 app。 */
    public static String floatBubbleStyle() {
        String v = s("floatBubbleStyle", "app");
        return ("gallery".equals(v) || "none".equals(v)) ? "app" : v;
    }
    public static void setFloatBubbleStyle(Context c, String v) {
        String k = v == null ? "app" : v;
        if (!"app".equals(k) && !"custom".equals(k) && !"folder".equals(k)) k = "app";
        setSetting(c, "floatBubbleStyle", k);
    }

    /**
     * 悬浮球专用「圆形 logo」的配色表 —— 与 brand/icon-palette.html / PALETTE_LOGO /
     * res/drawable/ic_launcher_bg_*.xml 的 15 套渐变一一对应。
     * 悬浮球不再加载 adaptive ic_launcher（它带遮罩残边，会在左上角留一条黑线），
     * 而是由 GalleryService 自己画圆形底 + 里面的圆环 / 刻度 / 光点，不要回退箭头。
     */
    public static final class Logo {
        public final int[] cols;      /* 渐变端点，2~3 个 */
        public final int ink;         /* 图案颜色（浅底用深色） */
        public final float tick;      /* 四向刻度透明度 */
        public final boolean vert;    /* 竖直渐变（olive） */
        public final boolean radial;  /* 径向渐变（sky） */
        Logo(int[] c, int i, float t, boolean v, boolean r) {
            cols = c; ink = i; tick = t; vert = v; radial = r;
        }
    }
    public static Logo paletteLogo() {
        String p = s("palette", "olive");
        switch (p) {
            case "sand":       return new Logo(new int[]{0xFFB45309,0xFFF59E0B},                 0xFFFFFFFF, .42f, false, false);
            case "cocoa":      return new Logo(new int[]{0xFF9C4A21,0xFFC9793F,0xFFE2A374},     0xFFFFFFFF, .42f, false, false);
            case "sunset":     return new Logo(new int[]{0xFF8B2E63,0xFFE85A0C,0xFFF59E0B},     0xFFFFFFFF, .42f, false, false);
            case "rose":       return new Logo(new int[]{0xFF9F1239,0xFFFB3B58},                 0xFFFFFFFF, .42f, false, false);
            case "plum":       return new Logo(new int[]{0xFF7C3AED,0xFFDB2777,0xFFF9A8D4},     0xFFFFFFFF, .42f, false, false);
            case "mist":       return new Logo(new int[]{0xFFFFF8EA,0xFFFDE7BF},                 0xFFB45309, .50f, false, false);
            case "ink":        return new Logo(new int[]{0xFF1A1512,0xFF4A3418},                 0xFFFFE9C2, .55f, false, false);
            case "slate":      return new Logo(new int[]{0xFF5E6878,0xFF8E9BAC},                 0xFFFFFFFF, .42f, false, false);
            case "lavender":   return new Logo(new int[]{0xFF6425C9,0xFFA855F7,0xFF38BDF8},     0xFFFFFFFF, .42f, false, false);
            case "lightspeed": return new Logo(new int[]{0xFF3730A3,0xFF6366F1,0xFFA5B4FC},     0xFFFFFFFF, .42f, false, false);
            case "aurora":     return new Logo(new int[]{0xFF4338CA,0xFF22D3EE},                 0xFFFFFFFF, .42f, false, false);
            case "ocean":      return new Logo(new int[]{0xFF1D4ED8,0xFF38BDF8},                 0xFFFFFFFF, .42f, false, false);
            case "sky":        return new Logo(new int[]{0xFF1B6E8C,0xFF67E8F9,0xFF0F5A75},     0xFFFFFFFF, .42f, false, true);
            case "forest":     return new Logo(new int[]{0xFF0F766E,0xFF34D399},                 0xFFFFFFFF, .42f, false, false);
            case "olive":
            default:           return new Logo(new int[]{0xFFA06A18,0xFFDFAF56,0xFFF5DC96},     0xFFFFFFFF, .42f, true,  false);
        }
    }
    /** 自定义悬浮球图标（content URI，可空）。 */
    public static String floatBubbleImage() { return s("floatBubbleImage", ""); }
    public static void setFloatBubbleImage(Context c, String v) {
        setSetting(c, "floatBubbleImage", v == null ? "" : v);
    }
    /** 悬浮球「文件夹随机」图标所选目录的绝对路径。 */
    public static String floatBubbleFolder() { return s("floatBubbleFolder", ""); }
    public static void setFloatBubbleFolder(Context c, String v) {
        setSetting(c, "floatBubbleFolder", v == null ? "" : v);
    }
    /** 悬浮球「文件夹」图标是否按顺序循环切换（关 = 每次打开随机取一张，与旧行为一致）。 */
    /* ---------------------------------------------- 悬浮球手势映射
       每个手势存一个动作 id：expand / collapse / app / back / home / recents /
       shot / autofill / lock / none / task:<任务id>。 */
    private static final String[][] GESTURE_DEF = {
            {"floatTap1", "expand"}, {"floatTap2", "autofill"},
            {"floatDownShort", "recents"}, {"floatDownLong", "fullshot"},
            {"floatUp", "app"}, {"floatUpLong", "hideBubble"},
            {"floatSideShort", "back"}, {"floatSideLong", "home"},
            {"floatHold", "expand"},
            {"floatGfoldUp", "none"}, {"floatGfoldDown", "none"}
    };

    public static String gesture(String key) {
        String d = "none";
        for (String[] g : GESTURE_DEF) if (g[0].equals(key)) { d = g[1]; break; }
        return s(key, d);
    }

    public static void setGesture(Context c, String key, String v) {
        setSetting(c, key, v == null || v.isEmpty() ? "none" : v);
    }

    /** 请求截屏时自动点掉系统的「将开始截取您的屏幕」授权窗。 */
    public static boolean autoConfirmShot() { return b("autoConfirmShot", true); }

    public static void setAutoConfirmShot(Context c, boolean on) {
        setSetting(c, "autoConfirmShot", Boolean.valueOf(on));
    }

    public static boolean floatBubbleLoop() { return b("floatBubbleLoop", true); }
    public static void setFloatBubbleLoop(Context c, boolean on) {
        setSetting(c, "floatBubbleLoop", Boolean.valueOf(on));
    }
    /** 每张动图播放次数（1–10 次，0 = 不限）。 */
    public static int floatBubbleGifRepeat() {
        int n = i("floatBubbleGifRepeat", 3);
        if (n < 0) n = 0;
        if (n > 10) n = 10;
        return n;
    }
    public static void setFloatBubbleGifRepeat(Context c, int n) {
        setSetting(c, "floatBubbleGifRepeat", String.valueOf(Math.max(0, Math.min(10, n))));
    }

    /* ------------------------------------------ 工具箱工作模式 */

    /**
     * 手势时限（毫秒）：从手指碰到悬浮球那一刻开始算，超过这个时长还没抬手，
     * 就一律当成「拖球」，不再回头去猜里面有没有某个手势。
     * 旧实现是抬手后（最长 620ms）拿整段轨迹逐条比对，先侧滑再上折再下折就会误判。
     */
    public static int gestureMs() {
        int v = i("floatGestureMs", 260);
        return Math.max(120, Math.min(800, v));
    }

    /** 准星颜色（默认品牌红）。 */
    public static int toolPtrColor() { return color("toolPtrColor", 0xFFE60023); }
    /** 工具箱结果卡的文字色 / 背景色 / 背景不透明度。默认白底 70%、黑字。 */
    public static int toolFg() { return color("toolFg", 0xFF000000); }
    public static int toolBg() { return color("toolBg", 0xFFFFFFFF); }
    public static int toolBgAlpha() {
        int a = i("toolBgAlpha", 70);
        return Math.max(20, Math.min(100, a));
    }

    /** 这个工具是否在悬浮球的「工具箱」分区里显示（网页里关掉启用就隐藏）。 */
    public static boolean toolOn(String kind) {
        if (kind == null || kind.isEmpty()) return false;
        Object v = sSettings.opt("toolOff");
        if (v == null) return true;
        /* 网页存的是数组；optString() 对数组不一定给出 JSON 文本，这里按类型分开处理。 */
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int k = 0; k < a.length(); k++)
                if (kind.equals(a.optString(k, ""))) return false;
            return true;
        }
        String raw = String.valueOf(v).trim();
        if (raw.isEmpty() || "null".equals(raw)) return true;
        try {
            JSONArray a = new JSONArray(raw);
            for (int k = 0; k < a.length(); k++)
                if (kind.equals(a.optString(k, ""))) return false;
            return true;
        } catch (Throwable ignored) { }
        /* 也兼容逗号分隔的老写法 */
        for (String t : raw.split("[,，\\s\"\\[\\]]+")) if (kind.equals(t)) return false;
        return true;
    }

    /** 解析 #RGB / #RRGGBB / #AARRGGBB 三种写法，失败回落默认值。 */
    private static int color(String key, int def) {
        String v = s(key, "").trim();
        if (v.isEmpty()) return def;
        try {
            if (v.startsWith("#")) v = v.substring(1);
            if (v.length() == 8) return (int) Long.parseLong(v, 16);
            if (v.length() == 6) return 0xFF000000 | (int) Long.parseLong(v, 16);
            if (v.length() == 3) {
                StringBuilder sb = new StringBuilder("#");
                for (int k = 0; k < 3; k++) { sb.append(v.charAt(k)).append(v.charAt(k)); }
                return 0xFF000000 | (int) Long.parseLong(sb.substring(1), 16);
            }
        } catch (Throwable ignored) { }
        return def;
    }

    /**
     * 当前配色的主色。折叠贴图后露出的那条要用「当前配色主色」，
     * 原生侧拿不到 CSS 变量，这里按配色 key 复刻一份（取浅色主题那一档，
     * 深色主题下也是同一个色相，挂在屏幕边上都够醒目）。
     */
    public static int paletteAccent() {
        String p = s("palette", "olive");
        switch (p) {
            case "aurora": return 0xFF0A6A99;
            case "mist": return 0xFFB45309;
            case "sand": return 0xFFBD7422;
            case "ink": return 0xFF3C4657;
            case "ocean": return 0xFF1F59E0;
            case "forest": return 0xFF0B7F5A;
            case "rose": return 0xFFDB3A72;
            case "lavender": return 0xFF7C3AED;
            case "sunset": return 0xFFEA6A2E;
            case "sky": return 0xFF057F7F;
            case "plum": return 0xFFBE185D;
            case "olive": return 0xFFA16207;
            case "slate": return 0xFF475569;
            case "cocoa": return 0xFF9A5B32;
            case "lightspeed": return 0xFF5546E8;
            default: return 0xFFA16207;
        }
    }
    /** 展开方式：long=长按拖动松手打开，tap=逐层点击。 */
    public static String floatMode() { return s("floatMode", "long"); }
    public static void setFloatMode(Context c, String v) {
        setSetting(c, "floatMode", "tap".equals(v) ? "tap" : "long");
    }
    /** 是否隐藏藏影阁前台服务通知。 */
    public static boolean floatHideNotif() { return b("floatHideNotif", false); }
    public static void setFloatHideNotif(Context c, boolean on) {
        setSetting(c, "floatHideNotif", Boolean.valueOf(on));
    }
    /** 设置页改动即时下发原生，不必重开悬浮窗。 */
    public static void setFloatIdleSec(Context c, int sec) {
        setSetting(c, "floatIdleSec", String.valueOf(Math.max(0, Math.min(60, sec))));
    }
    public static void setFloatIdleAlpha(Context c, int pct) {
        setSetting(c, "floatIdleAlpha", String.valueOf(Math.max(10, Math.min(100, pct))));
    }
    public static void setFloatImageStyle(Context c, String v) {
        setSetting(c, "floatImageStyle", v == null ? "soft" : v);
    }
    public static void setFloatSize(Context c, int pct) {
        setSetting(c, "floatSize", String.valueOf(Math.max(80, Math.min(180, pct))));
    }
    /** 悬浮球位置记忆（屏幕宽高的比例，-1 表示未设置）。 */
    public static float floatPosX(Context c) { return sp(c).getFloat("float_pos_x", -1f); }
    public static float floatPosY(Context c) { return sp(c).getFloat("float_pos_y", -1f); }
    public static void setFloatPos(Context c, float x, float y) {
        sp(c).edit().putFloat("float_pos_x", x).putFloat("float_pos_y", y).apply();
    }
    /** 辅助功能防被杀开关。 */
    public static boolean a11yKeepAlive() { return b("a11yKeepAlive", false); }
    /** 相册截图监听游标：已收录的最后一条 MediaStore 图片 ID。 */
    public static long galleryLastShot(Context c) { return sp(c).getLong("gallery_last_shot", 0L); }
    public static void setGalleryLastShot(Context c, long id) {
        sp(c).edit().putLong("gallery_last_shot", id).apply();
    }
    public static int floatIdleMs() {
        int sec = i("floatIdleSec", 8);
        if (sec <= 0) return 0;
        return Math.min(60, sec) * 1000;
    }
    public static float floatIdleAlpha() {
        int a = i("floatIdleAlpha", 35);
        /* 设置里改成了 0–100 的滑条，0 就是完全透明。 */
        if (a < 0) a = 0;
        if (a > 100) a = 100;
        return a / 100f;
    }
    public static String floatImageStyle() { return s("floatImageStyle", "soft"); }
    /** 藏影阁本机内容扫描是否包含 .nomedia 目录（默认不包含，与相册一致）。 */
    public static boolean galleryNomedia() { return b("galleryNomedia", false); }
    public static void setGalleryNomedia(Context c, boolean on) {
        setSetting(c, "galleryNomedia", Boolean.valueOf(on));
    }

    /* ------------------------------- 藏影阁「白名单」 ------------------------------- */
    private static final String K_GALLERY_WHITE = "gallery_white";
    private static final String K_GALLERY_WHITE_ON = "gallery_white_on";

    /** 白名单：开启后只扫描这些目录（含子目录）里的文件。 */
    public static java.util.List<String> galleryWhite() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(s(K_GALLERY_WHITE, "[]"));
            for (int i = 0; i < a.length(); i++) {
                String p = a.optString(i, "").trim();
                if (!p.isEmpty()) out.add(p.replace('\\', '/'));
            }
        } catch (Throwable ignored) { }
        return out;
    }
    public static void setGalleryWhite(Context c, java.util.List<String> paths) {
        org.json.JSONArray a = new org.json.JSONArray();
        if (paths != null) for (String p : paths) {
            String v = p == null ? "" : p.trim().replace('\\', '/');
            if (!v.isEmpty()) a.put(v);
        }
        setSetting(c, K_GALLERY_WHITE, a.toString());
    }
    public static boolean galleryWhiteOn() { return b(K_GALLERY_WHITE_ON, false); }
    public static void setGalleryWhiteOn(Context c, boolean on) {
        setSetting(c, K_GALLERY_WHITE_ON, Boolean.valueOf(on));
    }

    /* ------------------------------- 藏影阁「忽略列表」 ------------------------------- */
    private static final String K_GALLERY_IGNORE = "gallery_ignore";

    /** 忽略列表：这些目录（含其所有子目录）里的文件不参与藏影阁扫描。 */
    public static java.util.List<String> galleryIgnore() {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            org.json.JSONArray a = new org.json.JSONArray(s(K_GALLERY_IGNORE, "[]"));
            for (int i = 0; i < a.length(); i++) {
                String p = a.optString(i, "").trim();
                if (!p.isEmpty()) out.add(p.replace('\\', '/'));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    public static void setGalleryIgnore(Context c, java.util.List<String> paths) {
        org.json.JSONArray a = new org.json.JSONArray();
        if (paths != null) for (String p : paths) {
            String v = p == null ? "" : p.trim().replace('\\', '/');
            if (!v.isEmpty()) a.put(v);
        }
        setSetting(c, K_GALLERY_IGNORE, a.toString());
    }

    /* ------------------------------------------------ 藏影阁默认视频播放器（） */
    /** 选定的播放器包名；空 = 交给系统弹「用哪个应用打开」。 */
    public static String videoPlayerPkg() { return s("videoPlayerPkg", ""); }
    /** 选定的播放器子 Activity（可空，空则用包内默认的播放 Activity）。 */
    public static String videoPlayerAct() { return s("videoPlayerAct", ""); }
    public static void setVideoPlayer(Context c, String pkg, String act) {
        setSetting(c, "videoPlayerPkg", pkg == null ? "" : pkg);
        setSetting(c, "videoPlayerAct", act == null ? "" : act);
    }
    /** 小窗播放：把已知的「小窗 / 悬浮窗」标记一起塞进 Intent。 */
    public static boolean videoSmallWindow() { return b("videoSmallWindow", false); }
    public static void setVideoSmallWindow(Context c, boolean on) {
        setSetting(c, "videoSmallWindow", Boolean.valueOf(on));
    }

    private static final String K_GALLERY = "gallery_items";
    public static String galleryRaw(Context c) { return sp(c).getString(K_GALLERY, "[]"); }
    public static void setGalleryRaw(Context c, String json) {
        sp(c).edit().putString(K_GALLERY, json == null ? "[]" : json).apply();
    }

    /* --------------------------------------- 手动管理的应用（） */
    private static final String K_MANAGED_APPS = "managed_apps";

    /** 用户手动登记的应用包名 / web id；与时光轴记录解耦，删记录后仍在。 */
    public static synchronized JSONArray managedApps(Context c) {
        try { return new JSONArray(sp(c).getString(K_MANAGED_APPS, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    public static synchronized String addManagedApp(Context c, String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return "";
        String key = pkg.trim();
        try {
            JSONArray a = managedApps(c), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i, "");
                if (!v.isEmpty() && !v.equals(key)) out.put(v);
            }
            out.put(key);
            sp(c).edit().putString(K_MANAGED_APPS, out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "addManagedApp: " + e); }
        return key;
    }

    public static synchronized void removeManagedApp(Context c, String key) {
        try {
            JSONArray a = managedApps(c), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i, "");
                if (!v.isEmpty() && !v.equals(key)) out.put(v);
            }
            sp(c).edit().putString(K_MANAGED_APPS, out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "removeManagedApp: " + e); }
    }

    /* --------------------------------------- ADB 历史设备（） */
    private static final String K_ADB_HISTORY = "adb_history";

    public static synchronized JSONArray adbHistory(Context c) {
        try { return new JSONArray(sp(c).getString(K_ADB_HISTORY, "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    /** 连接成功后登记；同一地址只保留一条，最多 8 条。 */
    public static synchronized void addAdbHistory(Context c, String endpoint, String name) {
        if (endpoint == null || endpoint.trim().isEmpty()) return;
        String ep = endpoint.trim();
        try {
            JSONArray old = adbHistory(c), out = new JSONArray();
            out.put(new JSONObject().put("ep", ep)
                    .put("name", name == null || name.isEmpty() ? ep : name)
                    .put("ts", System.currentTimeMillis()));
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null || ep.equals(o.optString("ep", ""))) continue;
                if (out.length() >= 8) break;
                out.put(o);
            }
            sp(c).edit().putString(K_ADB_HISTORY, out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "addAdbHistory: " + e); }
    }

    public static synchronized void clearAdbHistory(Context c) {
        sp(c).edit().remove(K_ADB_HISTORY).apply();
    }

    /** 删除单条历史设备记录。 */
    public static synchronized void removeAdbHistory(Context c, String endpoint) {
        if (endpoint == null || endpoint.trim().isEmpty()) return;
        String ep = endpoint.trim();
        try {
            JSONArray old = adbHistory(c), out = new JSONArray();
            for (int i = 0; i < old.length(); i++) {
                JSONObject o = old.optJSONObject(i);
                if (o == null) continue;
                if (ep.equals(o.optString("ep", ""))) continue;
                out.put(o);
            }
            sp(c).edit().putString(K_ADB_HISTORY, out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "removeAdbHistory: " + e); }
    }

    /* ---------------------------------------------------------- clipboard */
    /** SyncClipboard 是否同步图片与文件（默认开 —— 关掉就退回只同步纯文字）。 */
    public static boolean scFiles() { return b("scFiles", true); }
    /** 历史记录同步 —— 本机每条复制都实时上传（关闭时只在手动同步里推最新一条）。 */
    public static boolean clipHistorySync() { return b("clipHistorySync", true); }
    /** 自动下载图片 —— 关闭后远端图片只记文件名与体积，不落盘。 */
    public static boolean scAutoImage() { return b("scAutoImage", true); }

    public static String lastClip(Context c) { return sp(c).getString(K_LAST_CLIP, ""); }
    public static void setLastClip(Context c, String s) {
        sp(c).edit().putString(K_LAST_CLIP, s == null ? "" : s).apply();
    }

    /* ------------------------------------------------ 同名多账号填充策略 */
    /** ask=每次弹窗选择 / default=优先默认账号 / recent=使用最近使用
     *  notify=通知栏列出账号选择 / danmaku=弹幕逐条列出账号 / bubble=气泡逐条列出账号。 */
    public static String vaultFillMode() {
        String m = s("vaultFillMode", "ask");
        return "default".equals(m) || "recent".equals(m) || "notify".equals(m)
                || "danmaku".equals(m) || "bubble".equals(m) ? m : "ask";
    }

    /** 脚本能力级别 1=只读 2=标准 3=全部，默认标准。 */
    public static int jsLevel() {
        String v = s("jsLevel", "standard");
        if ("read".equals(v)) return 1;
        if ("full".equals(v)) return 3;
        return 2;
    }

    public static JSONArray vaultDefaults(Context c) {
        try { return new JSONArray(sp(c).getString("vault_defaults", "[]")); }
        catch (Exception e) { return new JSONArray(); }
    }

    /**
     * 「浏览器列表」—— 用户指定哪些应用算浏览器（按包名），只有这些应用会走网页文字匹配。
     * 存储格式升级为 [{pkg,name}] —— 密码本只要显示名字，不该为了拿图标去拉全部应用。
     * 老数据是纯包名字符串数组，这里兼容读取。
     */
    public static JSONArray vaultBrowsers(Context c) {
        JSONArray out = new JSONArray();
        try {
            JSONArray raw = new JSONArray(sp(c).getString("vault_browsers", "[]"));
            for (int i = 0; i < raw.length(); i++) {
                Object o = raw.opt(i);
                String pkg = o instanceof org.json.JSONObject
                        ? ((org.json.JSONObject) o).optString("pkg", "") : raw.optString(i, "");
                pkg = pkg == null ? "" : pkg.trim();
                if (!pkg.isEmpty() && !containsPkg(out, pkg)) out.put(pkg);
            }
        } catch (Exception e) { }
        return out;
    }

    /** 浏览器列表里保存的显示名（包名 → 名称），拿不到就给空串。 */
    public static JSONObject vaultBrowserLabels(Context c) {
        JSONObject out = new JSONObject();
        try {
            JSONArray raw = new JSONArray(sp(c).getString("vault_browsers", "[]"));
            for (int i = 0; i < raw.length(); i++) {
                Object o = raw.opt(i);
                if (!(o instanceof org.json.JSONObject)) continue;
                org.json.JSONObject j = (org.json.JSONObject) o;
                String pkg = j.optString("pkg", "").trim();
                if (!pkg.isEmpty()) out.put(pkg, j.optString("name", ""));
            }
        } catch (Exception e) { }
        return out;
    }

    public static boolean isVaultBrowser(Context c, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        JSONArray a = vaultBrowsers(c);
        for (int i = 0; i < a.length(); i++) if (pkg.equals(a.optString(i, ""))) return true;
        return false;
    }

    public static synchronized void setVaultBrowsers(Context c, JSONArray list) {
        setVaultBrowsers(c, list, null);
    }

    /** 保存包名 + 显示名（names 可为空，缺名字时只存包名）。 */
    public static synchronized void setVaultBrowsers(Context c, JSONArray list,
                                                     org.json.JSONObject names) {
        JSONArray out = new JSONArray();
        try {
            for (int i = 0; list != null && i < list.length(); i++) {
                Object o = list.opt(i);
                String pkg = o instanceof org.json.JSONObject
                        ? ((org.json.JSONObject) o).optString("pkg", "") : list.optString(i, "");
                pkg = pkg == null ? "" : pkg.trim();
                if (pkg.isEmpty() || containsPkg(out, pkg)) continue;
                String nm = names == null ? "" : names.optString(pkg, "");
                out.put(new org.json.JSONObject().put("pkg", pkg).put("name", nm));
            }
            sp(c).edit().putString("vault_browsers", out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "setVaultBrowsers: " + e); }
    }

    private static boolean containsPkg(JSONArray a, String pkg) {
        for (int i = 0; i < a.length(); i++) if (pkg.equals(a.optString(i, ""))) return true;
        return false;
    }

    public static boolean isVaultDefault(Context c, String id) {
        JSONArray a = vaultDefaults(c);
        for (int i = 0; i < a.length(); i++) if (id.equals(a.optString(i, ""))) return true;
        return false;
    }

    public static synchronized void setVaultDefault(Context c, String id, boolean on) {
        if (id == null || id.isEmpty()) return;
        try {
            JSONArray a = vaultDefaults(c), out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                String v = a.optString(i, "");
                if (!v.isEmpty() && !v.equals(id)) out.put(v);
            }
            if (on) out.put(id);
            sp(c).edit().putString("vault_defaults", out.toString()).apply();
        } catch (Exception e) { Log.w(TAG, "setVaultDefault: " + e); }
    }

    private static String normLabel(String s) {
        String k = (s == null ? "" : s.trim().toLowerCase(java.util.Locale.ROOT));
        return k.replaceAll("[^a-z0-9\u4e00-\u9fa5]", "_");
    }

    public static String lastFillId(Context c, String label) {
        return sp(c).getString("fill_last_" + normLabel(label), "");
    }

    public static void setLastFillId(Context c, String label, String id) {
        sp(c).edit().putString("fill_last_" + normLabel(label), id).apply();
    }
}

package app.rewind.tm;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Maps Android package names onto the app identities used by the Web UI.
 *  meta() also ships the real launcher icon as a small base64 PNG so the
 *  timeline shows genuine app icons instead of generated letter tiles. */
public final class AppCatalog {
    private static final String[][] KNOWN = {
            {"com.tencent.mm", "wechat", "微信", "微", "社交通讯"},
            {"com.tencent.mobileqq", "qq", "QQ", "Q", "社交通讯"},
            {"com.ss.android.lark", "feishu", "飞书", "飞", "协作"},
            {"com.alibaba.android.rimet", "dingtalk", "钉钉", "钉", "协作"},
            {"com.android.chrome", "chrome", "Chrome", "C", "浏览器"},
            {"com.google.android.apps.messaging", "sms", "短信", "信", "通讯"},
            {"com.android.mms", "sms", "短信", "信", "通讯"},
            {"com.google.android.gm", "mail", "邮件", "M", "办公"},
            {"com.microsoft.office.outlook", "mail", "邮件", "M", "办公"},
            {"com.notion.id", "notion", "Notion", "N", "知识库"},
            {"com.termux", "vscode", "终端", "V", "开发"},
            {"com.twitter.android", "x", "X", "X", "社交"},
            {"com.x.android", "x", "X", "X", "社交"},
            {"com.samsung.android.app.notes", "notes", "备忘录", "备", "效率工具"},
            {"com.miui.notes", "notes", "备忘录", "备", "效率工具"},
            {"com.google.android.apps.docs", "notion", "文档", "N", "知识库"},
            {"com.google.android.googlequicksearchbox", "search", "搜索", "搜", "工具"},
            {"com.baidu.searchbox", "search", "搜索", "搜", "工具"},
            {"app.rewind.tm", "notes", "拾光机", "拾", "工具"}
    };

    private static final String[][] PALETTE = {
            {"#6aa9f8", "#3b78dd"}, {"#9b8af5", "#6b52d8"}, {"#5bc8f5", "#2b91d8"},
            {"#f19a7d", "#d76a4f"}, {"#8ed36b", "#4ea33c"}, {"#f6c453", "#e89720"},
            {"#f08fb0", "#d2557f"}, {"#63cfb6", "#209a83"}
    };

    private static final Map<String, String> ICON_CACHE = new HashMap<>();

    private AppCatalog() {}

    public static String idFor(String pkg) {
        if (pkg == null || pkg.isEmpty()) return "notes";
        if (pkg.indexOf('.') < 0) return pkg; // already a web-side demo id
        for (String[] k : KNOWN) if (k[0].equals(pkg)) return k[1];
        return pkg;
    }

    /** 反查内置映射的包名，用于按应用 id 解除通知黑名单时一并清掉包名键。 */
    public static String pkgFor(String id) {
        if (id == null || id.isEmpty()) return "";
        if (id.indexOf('.') >= 0) return id;
        for (String[] k : KNOWN) if (k[1].equals(id)) return k[0];
        return id;
    }

    public static String label(Context c, String pkg) {        if (pkg != null && pkg.indexOf('.') < 0) {
            for (String[] k : KNOWN) if (k[1].equals(pkg)) return k[2];
        }
        if (pkg != null) {
            for (String[] k : KNOWN) if (k[0].equals(pkg)) return k[2];
            try {
                PackageManager pm = c.getPackageManager();
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                CharSequence s = pm.getApplicationLabel(ai);
                if (s != null && s.length() > 0) return s.toString();
            } catch (Exception ignored) { }
        }
        return pkg == null ? "未知应用" : pkg;
    }

    private static int hue(String pkg) {
        int h = 0;
        for (int i = 0; i < pkg.length(); i++) h = h * 31 + pkg.charAt(i);
        return Math.abs(h);
    }

    /** Public accessor: notifications ship the sender's real icon inline. */
    public static String icon(Context c, String pkg) { return realIcon(c, pkg); }

    /** 应用被卸载/重装后要丢掉旧的图标缓存，否则一直拿到空图标。 */
    public static void forget(String pkg) {
        if (pkg == null || pkg.isEmpty()) return;
        synchronized (ICON_CACHE) { ICON_CACHE.remove(pkg); }
    }

    public static void clearIcons() {
        synchronized (ICON_CACHE) { ICON_CACHE.clear(); }
    }

    /** 包还在不在（手动添加应用时判断要不要提示「未安装」）。 */
    public static boolean installed(Context c, String pkg) {
        if (pkg == null || pkg.indexOf('.') < 0) return false;
        try { return c.getPackageManager().getApplicationInfo(pkg, 0) != null; }
        catch (Throwable t) { return false; }
    }

    /** 48px launcher icon, cached per package, as an inline data URI. */
    private static String realIcon(Context c, String pkg) {
        if (pkg == null || pkg.indexOf('.') < 0) return "";
        synchronized (ICON_CACHE) {
            String hit = ICON_CACHE.get(pkg);
            if (hit != null) return hit;
        }
        String out = "";
        try {
            Drawable d = c.getPackageManager().getApplicationIcon(pkg);
            Bitmap bmp = Bitmap.createBitmap(48, 48, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bmp);
            d.setBounds(0, 0, 48, 48);
            d.draw(cv);
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, buf);
            bmp.recycle();
            out = "data:image/png;base64,"
                    + Base64.encodeToString(buf.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable ignored) { out = ""; }
        /* 只缓存成功的结果。以前把「取不到图标」的空字符串也缓存了，
           应用卸掉再装回来时缓存里还是空串，于是应用管理里永远没有图标。 */
        if (!out.isEmpty()) synchronized (ICON_CACHE) { ICON_CACHE.put(pkg, out); }
        return out;
    }

    public static JSONObject meta(Context c, String pkg) {
        String id = idFor(pkg);
        String name = label(c, pkg);
        String sh = "?";
        String cat = "其他应用";
        String[] color = PALETTE[hue(pkg == null ? "x" : pkg) % PALETTE.length];
        for (String[] k : KNOWN) {
            if (k[0].equals(pkg) || k[1].equals(id)) {
                sh = k[3]; cat = k[4];
                color = PALETTE[hue(k[1]) % PALETTE.length];
                if ("wechat".equals(k[1])) color = new String[]{"#3dd07f", "#16a75c"};
                else if ("notes".equals(k[1])) color = new String[]{"#f6c453", "#e89720"};
                break;
            }
        }
        if ("?".equals(sh)) {
            String t = name.trim();
            sh = t.isEmpty() ? "?" : t.substring(0, 1).toUpperCase(Locale.ROOT);
        }
        JSONObject o = new JSONObject();
        try {
            o.put("id", id).put("name", name).put("short", sh)
                    .put("c1", color[0]).put("c2", color[1]).put("cat", cat)
                    .put("pkg", pkg == null ? "" : pkg)
                    .put("installed", installed(c, pkg))
                    .put("icon", realIcon(c, pkg));
        } catch (Exception ignored) { }
        return o;
    }

    public static JSONArray metas(Context c, Set<String> packages) {
        JSONArray a = new JSONArray();
        Set<String> seen = new LinkedHashSet<>();
        for (String p : packages) if (seen.add(idFor(p))) a.put(meta(c, p));
        return a;
    }

    /**
     * 通知黑名单「从应用中选择」——列出本机所有有桌面入口的应用
     * （含系统应用，因为通知多半来自系统应用），按名称排序，带真实图标。
     */
    public static JSONArray installed(Context c) {
        JSONArray out = new JSONArray();
        try {
            android.content.pm.PackageManager pm = c.getPackageManager();
            java.util.List<android.content.pm.ApplicationInfo> all =
                    pm.getInstalledApplications(android.content.pm.PackageManager.GET_META_DATA);
            java.util.List<JSONObject> rows = new java.util.ArrayList<>();
            String self = c.getPackageName();
            for (android.content.pm.ApplicationInfo ai : all) {
                try {
                    if (ai == null || self.equals(ai.packageName)) continue;
                    if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
                    String name = String.valueOf(pm.getApplicationLabel(ai));
                    JSONObject o = new JSONObject()
                            .put("pkg", ai.packageName)
                            .put("name", name)
                            .put("system", (ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0)
                            .put("icon", realIcon(c, ai.packageName));
                    rows.add(o);
                } catch (Throwable ignored) { }
            }
            java.util.Collections.sort(rows, (x, y) -> {
                String a = x.optString("name", ""), b = y.optString("name", "");
                return a.compareToIgnoreCase(b);
            });
            for (JSONObject o : rows) out.put(o);
        } catch (Throwable ignored) { }
        return out;
    }
}

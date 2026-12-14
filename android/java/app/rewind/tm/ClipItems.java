package app.rewind.tm;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * R241：剪切板里的图片与文件。
 *
 * <p>剪切板原来只存文字：SyncClipboard 拉回来的图片 / 文件虽然落了盘，却完全不出现在
 * 软件里。这里把两类内容也做成剪切板记录：</p>
 *
 * <ul>
 *   <li><b>图片</b>：只存一张 240px 的缩略图（base64 内联，列表直接预览），
 *       原图落在 {@code Rewind/Clipboard} 下，软件里不做二次处理。</li>
 *   <li><b>文件</b>：只存名称、体积与路径，软件里只显示名称；点开走系统查看器。</li>
 * </ul>
 *
 * <p>所有对外动作（打开 / 上传 / 下载）都收在这里，网页只发 id。</p>
 */
public final class ClipItems {

    private static final String TAG = "RewindClipItems";
    /** 缩略图边长：列表里 64dp 的卡片，240px 足够两倍屏。 */
    private static final int THUMB_PX = 240;

    public static final String KIND_TEXT = "text";
    public static final String KIND_IMAGE = "image";
    public static final String KIND_FILE = "file";

    private ClipItems() { }

    /** 图片 / 文件在软件里的落地目录（与 SyncClipboard 同步目录并列，便于统一清理）。 */
    public static File dir(Context c) {
        return Xfer.subDir(c, "Clipboard");
    }

    /* --------------------------------------------------------------- 写入 */

    /**
     * 记录一张图片。
     *
     * @param bmp  已经解码好的位图；为 null 时不生成缩略图
     * @param path 原图在磁盘上的绝对路径（没有就传空）
     * @param src  来源标记，例如 {@code sclip}（SyncClipboard）/ {@code share}
     */
    public static long addImage(Context c, Bitmap bmp, String name, String path, String src) {
        return addImage(c, bmp, name, path, src, "", 0L);
    }

    /**
     * R252：记一张「只知道名字、内容还在服务器上」的图片。
     *
     * @param remote 远端附件名（SyncClipboard 的 dataName），点「下载」时按它取那一份
     */
    public static long addImage(Context c, Bitmap bmp, String name, String path, String src,
                                String remote, long sizeHint) {
        if (c == null) return -1L;
        String thumb = thumbOf(bmp);
        String nm = name == null ? "" : name;
        long size = sizeHint;
        if (size <= 0 && path != null && !path.isEmpty()) {
            try { size = new File(path).length(); } catch (Throwable ignored) { }
        }
        long id = Store.get(c).addClipItem(KIND_IMAGE, nm, nm, size,
                mimeOf(nm, "image/*"), thumb, path == null ? "" : path, src,
                System.currentTimeMillis(), remote == null ? "" : remote);
        changed(c);
        return id;
    }

    /** 记录一个文件（只存名称与体积，内容留在原处）。 */
    public static long addFile(Context c, String name, long size, String mime,
                               String path, String src) {
        return addFile(c, name, size, mime, path, src, "");
    }

    /** R252：带远端附件名的文件记录（内容还没下载时 path 为空、remote 有值）。 */
    public static long addFile(Context c, String name, long size, String mime,
                               String path, String src, String remote) {
        if (c == null) return -1L;
        String nm = name == null || name.isEmpty() ? "文件" : name;
        if (size <= 0 && path != null && !path.isEmpty()) {
            try { size = new File(path).length(); } catch (Throwable ignored) { }
        }
        long id = Store.get(c).addClipItem(KIND_FILE, nm, nm, size,
                mime == null || mime.isEmpty() ? mimeOf(nm, "application/octet-stream") : mime,
                "", path == null ? "" : path, src, System.currentTimeMillis(),
                remote == null ? "" : remote);
        changed(c);
        return id;
    }

    /**
     * 把外部 {@code content://} 的图片抄进本机目录再记录 —— 分享进来的 URI
     * 授权只在本次会话有效，不抄一份，列表里的预览过一会儿就打不开了。
     */
    public static long addImageFromUri(Context c, Uri u, String src) {
        if (c == null || u == null) return -1L;
        String name = nameOf(c, u);
        File out = new File(dir(c), unique(dir(c), name));
        try (InputStream in = c.getContentResolver().openInputStream(u);
             FileOutputStream os = new FileOutputStream(out)) {
            if (in == null) return -1L;
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (Throwable t) {
            Log.w(TAG, "copy image: " + t);
            return -1L;
        }
        return addImage(c, decode(out.getAbsolutePath(), THUMB_PX), out.getName(),
                out.getAbsolutePath(), src);
    }

    /** 把外部 {@code content://} 的文件抄进本机目录再记录（文件只留名称与路径）。 */
    public static long addFileFromUri(Context c, Uri u, String src) {
        if (c == null || u == null) return -1L;
        String name = nameOf(c, u);
        File out = new File(dir(c), unique(dir(c), name));
        try (InputStream in = c.getContentResolver().openInputStream(u);
             FileOutputStream os = new FileOutputStream(out)) {
            if (in == null) return -1L;
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        } catch (Throwable t) {
            Log.w(TAG, "copy file: " + t);
            return -1L;
        }
        String mime = null;
        try { mime = c.getContentResolver().getType(u); } catch (Throwable ignored) { }
        return addFile(c, out.getName(), out.length(), mime, out.getAbsolutePath(), src);
    }

    /* --------------------------------------------------------------- 动作 */

    /** 打开：文字复制回系统剪切板；图片 / 文件交给系统查看器。 */
    public static String open(Context c, long id) {
        JSONObject row = Store.get(c).clipRow(id);
        if (row == null) return "记录不存在";
        String kind = row.optString("kind", KIND_TEXT);
        if (KIND_TEXT.equals(kind)) {
            try {
                ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("Rewind", row.optString("text", "")));
                    return "已复制";
                }
            } catch (Throwable t) { return "复制失败：" + t.getMessage(); }
            return "复制失败";
        }
        String path = row.optString("path", "");
        File f = path.isEmpty() ? null : new File(path);
        if ((f == null || !f.exists()) && !row.optString("remote", "").isEmpty()) {
            /* R252：远端记录还没落盘 —— 点「打开」就先取那一份再打开，
               用户不用先点下载再点打开两步走。 */
            String r = download(c, id);
            if (r.startsWith("下载失败")) return r;
            JSONObject again = Store.get(c).clipRow(id);
            path = again == null ? "" : again.optString("path", "");
            f = path.isEmpty() ? null : new File(path);
            row = again == null ? row : again;
            if (f == null || !f.exists()) return "文件不在本机，先下载";
        }
        if (f == null || !f.exists()) return "文件不在本机，先下载";
        try {
            Uri u = FileOpenProvider.uriOf(f);
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(u, row.optString("mime", "*/*"))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return "";
        } catch (Throwable t) {
            return "没有能打开它的应用";
        }
    }

    /** 上传：把这个附件按 SyncClipboard 的类型推给服务器。 */
    public static String upload(Context c, long id) {
        JSONObject row = Store.get(c).clipRow(id);
        if (row == null) return "记录不存在";
        String kind = row.optString("kind", KIND_TEXT);
        if (KIND_TEXT.equals(kind)) {
            return SyncClipboard.pushText(c, row.optString("text", ""));
        }
        String path = row.optString("path", "");
        File f = path.isEmpty() ? null : new File(path);
        if (f == null || !f.exists()) return "附件不在本机，无法上传";
        String name = row.optString("name", f.getName());
        String mime = row.optString("mime", "");
        String type = KIND_IMAGE.equals(kind) || mime.startsWith("image/") ? "Image" : "File";
        try {
            byte[] data = read(f);
            /* R267：手动点上传不受「同步图片与文件」开关限制 */
            return SyncClipboard.pushManual(c, data, name, type);
        } catch (Throwable t) {
            return "上传失败：" + t.getMessage();
        }
    }

    /**
     * 下载：附件不在本机时，从 SyncClipboard 服务器取回当前那一条。
     *
     * <p>协议只提供「拿最新 profile + 附件」，没有按条下载的接口，
     * 所以这里重跑一次拉取，成功后再按内容归类记录。</p>
     */
    public static String download(Context c, long id) {
        JSONObject row = Store.get(c).clipRow(id);
        if (row == null) return "记录不存在";
        String path = row.optString("path", "");
        File f = path.isEmpty() ? null : new File(path);
        if (f != null && f.exists() && f.length() > 0) return "已经在本机：" + f.getName();
        String kind = row.optString("kind", KIND_FILE);
        String remote = row.optString("remote", "");
        try {
            File got;
            if (!remote.isEmpty()) {
                /* R252：按这条记录自己的远端附件名取 —— 以前一律重跑 pull，
                   拿到的是服务器「当前」那一条，历史记录怎么点都下载到最新一个。 */
                got = SyncClipboard.fetchNamed(c, remote);
            } else {
                String msg = SyncClipboard.pull(c, null);
                String saved = SyncClipboard.lastSavedPath();
                got = saved.isEmpty() ? null : new File(saved);
                if (got == null || !got.exists() || got.length() <= 0) {
                    return "下载失败：文件没有落盘（" + msg + "）";
                }
            }
            if (got == null || !got.exists() || got.length() <= 0) {
                return "下载失败：服务器上没有这个附件";
            }
            /* R248：原来是「调用 pull 就算成功」，远端没给附件也提示已下载 */
            Store.get(c).setClipPath(id, got.getAbsolutePath(), got.length());
            if (KIND_IMAGE.equals(kind) || row.optString("mime", "").startsWith("image/")) {
                Bitmap bmp = decode(got.getAbsolutePath(), THUMB_PX);
                String th = thumbOf(bmp);
                if (!th.isEmpty()) Store.get(c).setClipThumb(id, th);
                if (bmp != null) bmp.recycle();
            }
            changed(c);
            return "已下载：" + got.getName();
        } catch (Throwable t) {
            String m = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            return "下载失败：" + m;
        }
    }

    /* --------------------------------------------------------------- 工具 */

    private static void changed(Context c) {
        try {
            c.sendBroadcast(new Intent(StenographerService.ACTION_RECORDS_CHANGED)
                    .putExtra(StenographerService.EXTRA_CATS, "clipboard")
                    .setPackage(c.getPackageName()));
        } catch (Throwable ignored) { }
    }

    /** 缩略图转 data URI；解码失败返回空串（列表就只显示占位）。 */
    private static String thumbOf(Bitmap bmp) {
        if (bmp == null) return "";
        try {
            Bitmap small = bmp;
            int max = Math.max(bmp.getWidth(), bmp.getHeight());
            if (max > THUMB_PX) {
                float s = THUMB_PX / (float) max;
                small = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(bmp.getWidth() * s)),
                        Math.max(1, Math.round(bmp.getHeight() * s)), true);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            small.compress(Bitmap.CompressFormat.JPEG, 72, out);
            if (small != bmp) small.recycle();
            return "data:image/jpeg;base64,"
                    + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static Bitmap decode(String path, int maxPx) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            int max = Math.max(o.outWidth, o.outHeight);
            int sample = 1;
            while (max / sample > maxPx * 2) sample *= 2;
            BitmapFactory.Options o2 = new BitmapFactory.Options();
            o2.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, o2);
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] read(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    private static String nameOf(Context c, Uri u) {
        String n = SyncClipboard.queryName(c, u);
        if (n == null || n.trim().isEmpty()) n = "clip_" + System.currentTimeMillis();
        return Xfer.safeName(n);
    }

    private static String unique(File dir, String name) {
        String base = name == null ? "" : name;
        if (base.isEmpty()) base = "clip";
        File f = new File(dir, base);
        if (!f.exists()) return base;
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : "";
        for (int i = 2; i < 1000; i++) {
            String cand = stem + "-" + i + ext;
            if (!new File(dir, cand).exists()) return cand;
        }
        return base;
    }

    private static String mimeOf(String name, String def) {
        String n = name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".zip")) return "application/zip";
        if (n.endsWith(".mp4")) return "video/mp4";
        return def;
    }
}

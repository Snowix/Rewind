package app.rewind.tm;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * R197：把本机文件以 content:// 暴露给系统查看器（超级搜索里点一个文件就能打开）。
 *
 * <p>只读、不导出，靠 {@code grantUriPermissions} 临时授权给查看方。
 * URI 的 path 就是文件的绝对路径，并且**必须在外部存储根之下**（防目录穿越 / 防读到私有目录）。</p>
 */
public final class FileOpenProvider extends ContentProvider {

    public static final String AUTHORITY = "app.rewind.tm.fileopen";

    /**
     * 给一个文件生成可授权的 content URI。
     *
     * <p>用 {@code path()} 而不是 {@code encodedPath()}：后者要求传进来的是「已编码」的串，
     * 文件名里只要有一个 % 或空格，接收方 {@code getPath()} 解码回来就不是原路径，
     * 表现就是对方报 file not found。</p>
     */
    public static Uri uriOf(File f) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY)
                .path(f.getAbsolutePath()).build();
    }

    /**
     * 常见办公 / 压缩 / 文本类型的 MIME。
     *
     * <p>系统 {@link MimeTypeMap} 在部分 ROM 上认不全 xls / ppt 这类老格式，
     * 认不出就退成 {@code application/octet-stream}，系统选择器会只列出
     * 「能打开任意二进制」的应用 —— 表现就是 xls 弹出来的打开方式不对。</p>
     */
    static String mimeOfName(String name) {
        String n = name == null ? "" : name;
        int dot = n.lastIndexOf('.');
        String e = dot < 0 ? "" : n.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        switch (e) {
            case "xls":  return "application/vnd.ms-excel";
            case "xlsx": return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case "doc":  return "application/msword";
            case "docx": return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "ppt":  return "application/vnd.ms-powerpoint";
            case "pptx": return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case "pdf":  return "application/pdf";
            case "csv":  return "text/csv";
            case "md":   return "text/markdown";
            case "txt": case "log": case "json": case "xml":
            case "yaml": case "yml": case "ini": case "rtf":
                return "text/plain";
            case "html": case "htm": case "xhtml":
                return "text/html";
            case "zip":  return "application/zip";
            case "rar":  return "application/vnd.rar";
            case "7z":   return "application/x-7z-compressed";
            case "tar":  return "application/x-tar";
            case "gz":   return "application/gzip";
            case "apk":  return "application/vnd.android.package-archive";
            case "epub": return "application/epub+zip";
            default: break;
        }
        try {
            String t = MimeTypeMap.getSingleton().getMimeTypeFromExtension(e);
            return (t == null || t.isEmpty()) ? "application/octet-stream" : t;
        } catch (Throwable t) { return "application/octet-stream"; }
    }

    /** 目录的 MIME —— 文件管理器靠它识别「这是一个文件夹」。 */
    public static final String MIME_DIR = "vnd.android.document/directory";

    private File resolve(Uri uri) {
        try {
            String p = uri == null ? null : uri.getPath();
            if (p == null || p.isEmpty() || p.contains("..")) return null;
            File f = new File(p);
            File root = Environment.getExternalStorageDirectory();
            if (root == null) return null;
            String base = root.getCanonicalPath();
            String target = f.getCanonicalPath();
            /* R202：目录也放行 —— 超级搜索点文件夹要靠它生成 content URI */
            if (!target.equals(base) && !target.startsWith(base + File.separator)) return null;
            return (f.isFile() || f.isDirectory()) ? f : null;
        } catch (Throwable t) { return null; }
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null || f.isDirectory())
            throw new FileNotFoundException("文件不存在或不在可访问范围内");
        /* 只读；但有的应用会带 "rw" / "wt" 进来，一律按只读开，不然直接抛异常 */
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /**
     * 查询。
     *
     * <p>除标准的 DISPLAY_NAME / SIZE 之外，额外按调用方要什么给什么 ——
     * 不少国内应用（WPS、QQ、微信、各家文件管理器）拿到 content:// 之后
     * 会先查 {@code _data} 拿真实路径再自己打开，查不到就报 file not found。</p>
     */
    @Override public Cursor query(Uri uri, String[] proj, String sel, String[] args, String sort) {
        File f = resolve(uri);
        String[] want = proj == null || proj.length == 0
                ? new String[]{ OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE }
                : proj;
        MatrixCursor c = new MatrixCursor(want, 1);
        if (f == null) return c;
        Object[] row = new Object[want.length];
        for (int i = 0; i < want.length; i++) {
            String k = want[i];
            if (OpenableColumns.DISPLAY_NAME.equals(k) || "_display_name".equals(k)) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(k) || "_size".equals(k)) row[i] = f.length();
            else if ("_data".equals(k) || MediaStoreColumns.DATA.equals(k)) row[i] = f.getAbsolutePath();
            else if ("_id".equals(k)) row[i] = 1L;
            else if ("mime_type".equals(k))
                row[i] = f.isDirectory() ? MIME_DIR : mimeOfName(f.getName());
            else if ("title".equals(k)) row[i] = f.getName();
            else if ("date_modified".equals(k)) row[i] = f.lastModified() / 1000L;
            else row[i] = null;
        }
        c.addRow(row);
        return c;
    }

    /** 兼容用 {@code openAssetFile} 读内容的老应用。 */
    @Override public android.content.res.AssetFileDescriptor openAssetFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null || f.isDirectory())
            throw new FileNotFoundException("文件不存在或不在可访问范围内");
        ParcelFileDescriptor pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
        return new android.content.res.AssetFileDescriptor(pfd, 0, f.length());
    }

    @Override public String getType(Uri uri) {
        File f = resolve(uri);
        if (f == null) return "application/octet-stream";
        return f.isDirectory() ? MIME_DIR : mimeOfName(f.getName());
    }

    /** 只用到的两个 MediaStore 列名常量（避免为一个字符串引入整个 MediaStore 依赖）。 */
    private static final class MediaStoreColumns {
        static final String DATA = "data";
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String sel, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues v, String sel, String[] args) { return 0; }
}

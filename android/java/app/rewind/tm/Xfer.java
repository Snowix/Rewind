package app.rewind.tm;

import android.content.Context;

import java.io.File;

/**
 * 公开版只保留 SyncClipboard 附件落盘所需的目录与文件名工具。
 * 与开发版的 Xfer 共用同一套根目录约定，避免两版收到同一台服务器的文件时落到不同位置。
 */
public final class Xfer {
    private Xfer() { }

    /** 各类内容的统一根目录：用户自选目录优先，其次是存储根目录的 Rewind，
     *  没有「所有文件访问」权限时退回应用私有目录。 */
    public static File rootDir(Context c) {
        try {
            String abs = Prefs.downloadDirPath(c);
            if (abs != null && !abs.isEmpty()) {
                File dir = new File(abs);
                if (!dir.exists()) dir.mkdirs();
                if (dir.isDirectory() && dir.canWrite()) return dir;
            }
        } catch (Throwable ignored) { }
        try {
            if (android.os.Build.VERSION.SDK_INT >= 30
                    && android.os.Environment.isExternalStorageManager()) {
                File dir = new File(android.os.Environment.getExternalStorageDirectory(), "Rewind");
                if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException();
                return dir;
            }
        } catch (Throwable ignored) { }
        File dir = new File(c.getExternalFilesDir(null), "Rewind");
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 根目录下的分类子目录（SyncClipboard 附件用），不存在就建。 */
    public static File subDir(Context c, String name) {
        File dir = new File(rootDir(c), name);
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    /** 文件名清洗：去掉路径分隔符与控制字符，避免写到目录外。 */
    public static String safeName(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) n = "file";
        n = n.replace('\\', '_').replace('/', '_').replace("..", "_");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (ch < 32 || ch == 127) continue;
            b.append(ch);
        }
        String out = b.toString().trim();
        return out.isEmpty() ? "file" : (out.length() > 120 ? out.substring(0, 120) : out);
    }
}

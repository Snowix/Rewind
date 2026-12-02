package app.rewind.tm;

import android.content.Context;

import java.io.File;
import java.util.Locale;

/**
 * 缓存统计与清理。
 *
 * <p>「本机占用」之前显示的是数据库记录条数，容易被误解成缓存体积；现在设置页改成
 * 「清除缓存」，这里负责统计 {@code cacheDir} 与外部 {@code cacheDir} 的真实大小，
 * 以及把它们清空。只碰缓存目录：数据库、密码本、备份与设置都不动。
 */
final class Caches {

    private Caches() { }

    /** 缓存总字节数。 */
    static long size(Context c) {
        long n = 0L;
        n += dirSize(c.getCacheDir());
        try {
            File ext = c.getExternalCacheDir();
            if (ext != null) n += dirSize(ext);
        } catch (Throwable ignored) { }
        /* 代码缓存（dex / jit profile）也算缓存，不让它一直涨。 */
        try {
            File code = c.getCodeCacheDir();
            if (code != null) n += dirSize(code);
        } catch (Throwable ignored) { }
        return n;
    }

    /** 清空缓存目录，返回释放的字节数。 */
    static long clear(Context c) {
        long before = size(c);
        wipe(c.getCacheDir());
        try {
            File ext = c.getExternalCacheDir();
            if (ext != null) wipe(ext);
        } catch (Throwable ignored) { }
        long after = size(c);
        long freed = before - after;
        return freed > 0 ? freed : 0L;
    }

    /** 人类可读体积：1023 B / 12.4 KB / 3.6 MB。 */
    static String label(long bytes) {
        if (bytes <= 0) return "0 KB";
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    private static long dirSize(File f) {
        if (f == null) return 0L;
        if (f.isFile()) return f.length();
        File[] kids = f.listFiles();
        if (kids == null) return 0L;
        long n = 0L;
        for (File k : kids) n += dirSize(k);
        return n;
    }

    /** 只删目录里的内容，保留目录本身（删掉 cacheDir 本身系统也能重建，但没必要）。 */
    private static void wipe(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            try {
                if (k.isDirectory()) {
                    wipe(k);
                    //noinspection ResultOfMethodCallIgnored
                    k.delete();
                } else {
                    //noinspection ResultOfMethodCallIgnored
                    k.delete();
                }
            } catch (Throwable ignored) { }
        }
    }
}

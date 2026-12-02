package app.rewind.tm;

import android.content.Context;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 详细日志：默认关闭，由「设置 → 权限、日志与合规 → 详细日志」开关控制。
 * 只记录诊断事件（服务状态、权限变化、采集/填充结果、错误），
 * 绝不写入输入正文、账号、密码、通知内容或剪切板文本。
 * 日志文件保存在应用私有目录，仅在用户主动导出/分享时才离开设备。
 */
public final class DiagLog {
    private static final String FILE = "rewind-diag.log";
    private static final long MAX_BYTES = 256 * 1024L;
    private static final SimpleDateFormat FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private DiagLog() {}

    public static void i(Context c, String tag, String msg) { write(c, "INFO ", tag, msg); }
    public static void w(Context c, String tag, String msg) { write(c, "WARN ", tag, msg); }
    public static void e(Context c, String tag, String msg) { write(c, "ERROR", tag, msg); }

    private static synchronized void write(Context c, String level, String tag, String msg) {
        try {
            if (c == null || !Prefs.verboseLog()) return;
            File f = new File(c.getFilesDir(), FILE);
            if (f.exists() && f.length() > MAX_BYTES) {
                File bak = new File(c.getFilesDir(), FILE + ".old");
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(bak);
            }
            String line = FMT.format(new Date()) + " " + level + " [" + tag + "] "
                    + String.valueOf(msg).replace('\n', ' ') + "\n";
            try (FileOutputStream out = new FileOutputStream(f, true)) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) { }
    }

    /** 导出内容 = 设备与环境说明 + 日志正文；不含任何用户数据。 */
    public static synchronized String read(Context c) {
        StringBuilder sb = new StringBuilder();
        sb.append("拾光机 Rewind 1.0.0 release · 详细日志\n");
        sb.append("导出时间: ").append(FMT.format(new Date())).append('\n');
        sb.append("设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" / Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        sb.append("说明: 日志仅含诊断事件，不含输入正文、账号、密码、通知内容与剪切板文本。\n");
        sb.append("------------------------------------------------------------\n");
        File f = new File(c.getFilesDir(), FILE);
        if (!f.exists()) {
            sb.append("（暂无日志。请先在「设置 → 权限、日志与合规」开启「详细日志」，复现问题后再导出。）\n");
            return sb.toString();
        }
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            sb.append(new String(bos.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            sb.append("读取日志失败: ").append(t).append('\n');
        }
        return sb.toString();
    }
}

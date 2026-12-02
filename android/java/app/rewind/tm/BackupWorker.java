package app.rewind.tm;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/** Builds / restores AES-256-GCM encrypted .rewind backups (local + WebDAV). */
public final class BackupWorker {
    private static final String TAG = "RewindBackup";
    public static final String ACTION_BACKUP = "app.rewind.tm.BACKUP";

    private BackupWorker() {}

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date());
    }
    private static String fileName() { return "rewind-" + stamp() + ".rewind"; }

    /** 导出/自动备份用 PIN 原文；未设置 PIN 时返回空串，表示明文备份（不加密）。 */
    private static String pass(Context c, String provided) {
        if (provided != null && !provided.isEmpty()) {
            if (provided.length() < 6) throw new IllegalArgumentException("PIN 至少 6 位");
            return provided;
        }
        if (!Prefs.hasPin(c)) return "";
        if (!Prefs.pinBackupReady(c))
            throw new IllegalStateException("请重新设置 6–8 位应用锁 PIN 码，备份将使用该 PIN 加密");
        String p = Prefs.backupPassword(c);
        if (p.length() < 6)
            throw new IllegalStateException("请重新设置 6–8 位应用锁 PIN 码");
        return p;
    }

    /** 口令为空 → 明文 JSON；否则 AES-256-GCM 加密容器。 */
    private static byte[] pack(String json, String pw) throws Exception {
        if (pw == null || pw.isEmpty())
            return json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return Crypto.encryptBackup(json, pw);
    }

    /** 自动识别加密 / 明文备份，加密文件在无口令时给出明确提示。 */
    private static String unpack(Context c, byte[] data, String provided) throws Exception {
        if (looksEncrypted(data)) {
            String pw = pass(c, provided);
            if (pw.isEmpty())
                throw new IllegalStateException("此备份已加密，请先输入导出时使用的 PIN 码");
            return Crypto.decryptBackup(data, pw);
        }
        String json = new String(data, java.nio.charset.StandardCharsets.UTF_8);
        if (!json.trim().startsWith("{"))
            throw new IllegalStateException("不是拾光机备份文件，或文件已损坏");
        return json;
    }

    public static byte[] build(Context c, String password) throws Exception {
        return pack(Store.get(c).backupPayload(c), pass(c, password));
    }

    /** Writes an encrypted export to Downloads (or app-private Documents on old devices). */
    public static String export(Context c, String password) throws Exception {
        byte[] data = build(c, password);
        String name = fileName();
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Rewind");
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IllegalStateException("无法创建下载文件");
            try (OutputStream os = c.getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new IllegalStateException("无法写入下载文件");
                os.write(data);
            }
            return "下载 / Rewind / " + name;
        }
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Rewind");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("无法创建备份目录");
        File f = new File(dir, name);
        try (FileOutputStream os = new FileOutputStream(f)) { os.write(data); }
        return f.getAbsolutePath();
    }

    /* ---------------- 只导出密码本（.acb 加密 / .txt 明文） ---------------- */

    private static String write(Context c, String name, String mime, byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
            cv.put(MediaStore.Downloads.MIME_TYPE, mime);
            cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Rewind");
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) throw new IllegalStateException("无法创建下载文件");
            try (OutputStream os = c.getContentResolver().openOutputStream(uri)) {
                if (os == null) throw new IllegalStateException("无法写入下载文件");
                os.write(data);
            }
            return "下载 / Rewind / " + name;
        }
        File dir = new File(c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Rewind");
        if (!dir.exists() && !dir.mkdirs()) throw new IllegalStateException("无法创建导出目录");
        File f = new File(dir, name);
        try (FileOutputStream os = new FileOutputStream(f)) { os.write(data); }
        return f.getAbsolutePath();
    }






    public static boolean looksEncrypted(byte[] data) {
        return data != null && data.length > 40 && startsWith(data, Crypto.MAGIC.getBytes());
    }

    private static boolean startsWith(byte[] a, byte[] b) {
        if (a.length < b.length) return false;
        for (int i = 0; i < b.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    /** Daily unattended backup: encrypted local snapshot, optionally uploaded. */
    public static void auto(Context c) {        try {
            if (!Prefs.autoBackup() && !Prefs.webdavEnabled()) return;
            byte[] data = build(c, null);
            File dir = new File(c.getFilesDir(), "backups");
            if (!dir.exists() && !dir.mkdirs()) return;
            File f = new File(dir, fileName());
            try (FileOutputStream os = new FileOutputStream(f)) { os.write(data); }
            File[] all = dir.listFiles((d, n) -> n.endsWith(".rewind"));
            if (all != null && all.length > 7) {
                Arrays.sort(all, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
                for (int i = 7; i < all.length; i++) all[i].delete();
            }
        } catch (Exception e) { Log.w(TAG, "auto backup: " + e); }
    }


    public static int importBytes(Context c, byte[] data, String password) throws Exception {
        String json = unpack(c, data, password);
        JSONObject root = new JSONObject(json);
        return Store.get(c).importBackup(c, root);
    }

    public static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }
}

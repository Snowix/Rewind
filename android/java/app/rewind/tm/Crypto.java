package app.rewind.tm;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** AES-256-GCM for vault fields, settings secrets and encrypted backups. */
public final class Crypto {
    public static final String MAGIC = "REWIND1\n";
    private static final String ALIAS = "rewind_local_key_v1";
    private static final String FALLBACK_FILE = "rewind_crypto";
    private static final String FALLBACK_KEY = "raw_key";
    private static final int ITER = 120_000;
    private static final SecureRandom RND = new SecureRandom();

    private Crypto() {}

    /* ---------------------------------------------- device-held local key */

    private static SecretKey localKey(Context c) throws Exception {
        try {
            KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
            ks.load(null);
            if (!ks.containsAlias(ALIAS)) {
                KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true)
                        .build());
                kg.generateKey();
            }
            return (SecretKey) ks.getKey(ALIAS, null);
        } catch (Exception keystoreFailure) {
            // Some devices invalidate hardware keys after a screen-lock change.
            SharedPreferences p = c.getSharedPreferences(FALLBACK_FILE, Context.MODE_PRIVATE);
            String raw = p.getString(FALLBACK_KEY, "");
            if (raw.isEmpty()) {
                byte[] k = new byte[32];
                RND.nextBytes(k);
                raw = Base64.encodeToString(k, Base64.NO_WRAP);
                p.edit().putString(FALLBACK_KEY, raw).apply();
            }
            return new SecretKeySpec(Base64.decode(raw, Base64.NO_WRAP), "AES");
        }
    }

    private static byte[] seal(SecretKey key, byte[] plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = c.getIV();
        byte[] ct = c.doFinal(plain);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(iv.length);
        o.write(iv);
        o.write(ct);
        return o.toByteArray();
    }

    private static byte[] open(SecretKey key, byte[] blob) throws Exception {
        int n = blob[0] & 0xff;
        if (n < 12 || n > 24 || blob.length <= n + 1) throw new IllegalArgumentException("bad blob");
        byte[] iv = Arrays.copyOfRange(blob, 1, 1 + n);
        byte[] ct = Arrays.copyOfRange(blob, 1 + n, blob.length);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        return c.doFinal(ct);
    }

    public static String encryptLocal(Context c, String plain) throws Exception {
        if (plain == null || plain.isEmpty()) return "";
        return Base64.encodeToString(seal(localKey(c), plain.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
    }

    public static String decryptLocal(Context c, String enc) throws Exception {
        if (enc == null || enc.isEmpty()) return "";
        return new String(open(localKey(c), Base64.decode(enc, Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }

    public static String encryptVault(Context c, String plain) throws Exception {
        return encryptLocal(c, plain == null ? "" : plain);
    }

    public static String decryptVault(Context c, String enc) throws Exception {
        return decryptLocal(c, enc);
    }

    /* ----------------------------------------- passphrase-based backups */

    private static SecretKey derive(String password, byte[] salt) throws Exception {
        SecretKeyFactory f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256");
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, ITER, 256);
        byte[] k = f.generateSecret(spec).getEncoded();
        spec.clearPassword();
        return new SecretKeySpec(k, "AES");
    }

    /** REWIND1\n | salt(16) | iv-len(1) | iv | AES-GCM(payload) */
    public static byte[] encryptBackup(String json, String password) throws Exception {
        return encryptBackupRaw(json.getBytes(StandardCharsets.UTF_8), password);
    }

    /** 载荷可能是 gzip 过的二进制，不能先转成字符串。 */
    public static byte[] encryptBackupRaw(byte[] payload, String password) throws Exception {
        if (password == null || password.length() < 6)
            throw new IllegalArgumentException("备份口令（PIN）至少 6 位");
        byte[] salt = new byte[16];
        RND.nextBytes(salt);
        byte[] blob = seal(derive(password, salt), payload);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(MAGIC.getBytes(StandardCharsets.US_ASCII));
        o.write(salt);
        o.write(blob);
        return o.toByteArray();
    }

    public static String decryptBackup(byte[] data, String password) throws Exception {
        return new String(decryptBackupRaw(data, password), StandardCharsets.UTF_8);
    }

    public static byte[] decryptBackupRaw(byte[] data, String password) throws Exception {
        byte[] magic = MAGIC.getBytes(StandardCharsets.US_ASCII);
        if (data == null || data.length < magic.length + 16 + 30 || !startsWith(data, magic))
            throw new IllegalArgumentException("不是拾光机加密备份，或文件已损坏");
        byte[] salt = Arrays.copyOfRange(data, magic.length, magic.length + 16);
        byte[] blob = Arrays.copyOfRange(data, magic.length + 16, data.length);
        return open(derive(password, salt), blob);
    }

    private static boolean startsWith(byte[] a, byte[] b) {
        if (a.length < b.length) return false;
        for (int i = 0; i < b.length; i++) if (a[i] != b[i]) return false;
        return true;
    }
}

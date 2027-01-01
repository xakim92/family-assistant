package io.github.semperfoderis.familyassistant;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** The data file, encrypted with an AES-256-GCM key that stays inside Android Keystore. */
final class Vault implements Core.Store {
    private static final String ALIAS = "family-data";
    private static Core core;
    private final AtomicFile file;

    private Vault(Context context) {
        file = new AtomicFile(new File(context.getFilesDir(), "data.bin"));
    }

    /** One Core for the screen and the notification service (same process). */
    static synchronized Core core(Context context) throws Exception {
        if (core == null) core = new Core(new Vault(context.getApplicationContext()));
        return core;
    }

    /** Delete the data and the key. Without the key, old copies of the file are unreadable. */
    static synchronized void wipe(Context context) throws Exception {
        if (core != null) core.close();
        new Vault(context).file.delete();
        File[] receipts = new File(context.getFilesDir(), "receipts").listFiles();
        if (receipts != null) for (File f : receipts) f.delete();
        CaptureProvider.file(context).delete();
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        ks.deleteEntry(ALIAS);
        core = null;
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        SecretKey k = (SecretKey) ks.getKey(ALIAS, null);
        if (k != null) return k;
        if (!create) throw new IllegalStateException("The encryption key is gone");
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    /** Receipt photos are separate files, encrypted with the same key. */
    static void saveReceipt(Context context, String id, byte[] jpeg) throws Exception {
        File dir = new File(context.getFilesDir(), "receipts");
        dir.mkdirs();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] body = c.doFinal(jpeg);
        try (FileOutputStream out = new FileOutputStream(new File(dir, id))) {
            out.write(c.getIV());
            out.write(body);
        }
    }

    static byte[] readReceipt(Context context, String id) throws Exception {
        if (!id.matches("[0-9a-f]+")) throw new IllegalArgumentException("file");
        byte[] b = new AtomicFile(new File(context.getFilesDir(), "receipts/" + id)).readFully();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, b, 0, 12));
        return c.doFinal(b, 12, b.length - 12);
    }

    static void deleteReceipt(Context context, String id) {
        if (id.matches("[0-9a-f]+")) new File(context.getFilesDir(), "receipts/" + id).delete();
    }

    /** Remove photos whose expense no longer exists (deleted on the other phone). */
    static void keepReceipts(Context context, java.util.Set<String> ids) {
        File[] files = new File(context.getFilesDir(), "receipts").listFiles();
        if (files != null) for (File f : files) if (!ids.contains(f.getName())) f.delete();
    }

    @Override
    public String load() throws Exception {
        if (!file.getBaseFile().exists() && !new File(file.getBaseFile() + ".bak").exists()) return "";
        byte[] b = file.readFully();
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, b, 0, 12));
        return new String(c.doFinal(b, 12, b.length - 12), StandardCharsets.UTF_8);
    }

    @Override
    public void save(String data) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(true));
        byte[] body = c.doFinal(data.getBytes(StandardCharsets.UTF_8));
        FileOutputStream out = file.startWrite();
        try {
            out.write(c.getIV());
            out.write(body);
            file.finishWrite(out);
        } catch (Exception e) {
            file.failWrite(out);
            throw e;
        }
    }
}

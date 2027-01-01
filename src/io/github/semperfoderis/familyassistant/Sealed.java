package io.github.semperfoderis.familyassistant;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

/** File for the second phone: PBKDF2-HMAC-SHA256 from a passphrase, then AES-256-GCM. */
public final class Sealed {
    private Sealed() {}

    private static final byte[] MAGIC = "FAM1".getBytes(StandardCharsets.US_ASCII);
    private static final int ROUNDS = 310_000;

    private static SecretKey key(char[] pass, byte[] salt) throws Exception {
        byte[] k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(new PBEKeySpec(pass, salt, ROUNDS, 256)).getEncoded();
        return new SecretKeySpec(k, "AES");
    }

    public static byte[] seal(String text, char[] pass) throws Exception {
        if (pass.length < 8) throw new IllegalArgumentException("passphrase");
        byte[] salt = new byte[16], iv = new byte[12];
        SecureRandom r = new SecureRandom();
        r.nextBytes(salt);
        r.nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key(pass, salt), new GCMParameterSpec(128, iv));
        byte[] body = c.doFinal(text.getBytes(StandardCharsets.UTF_8));
        byte[] out = Arrays.copyOf(MAGIC, 32 + body.length);
        System.arraycopy(salt, 0, out, 4, 16);
        System.arraycopy(iv, 0, out, 20, 12);
        System.arraycopy(body, 0, out, 32, body.length);
        return out;
    }

    public static String open(byte[] file, char[] pass) throws Exception {
        if (file.length < 48 || !Arrays.equals(Arrays.copyOf(file, 4), MAGIC))
            throw new IllegalArgumentException("file");
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(pass, Arrays.copyOfRange(file, 4, 20)),
                new GCMParameterSpec(128, Arrays.copyOfRange(file, 20, 32)));
        try {
            return new String(c.doFinal(file, 32, file.length - 32), StandardCharsets.UTF_8);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalArgumentException("passphrase");
        }
    }
}

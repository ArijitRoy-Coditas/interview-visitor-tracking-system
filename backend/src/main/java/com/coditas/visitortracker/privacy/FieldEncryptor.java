package com.coditas.visitortracker.privacy;

import com.coditas.visitortracker.common.AppProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/** AES-256-GCM for sensitive fields (ID proof numbers). Layout: [key id: 1 byte][iv: 12 bytes][ciphertext + tag]. */
@Component
public class FieldEncryptor {
    private static final byte KEY_ID = 1;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public FieldEncryptor(AppProperties props) {
        byte[] raw;
        try { raw = Base64.getDecoder().decode(props.encryptionKey() == null ? "" : props.encryptionKey().trim()); }
        catch (IllegalArgumentException e) { raw = new byte[0]; }
        if (raw.length != 32)
            throw new IllegalStateException("app.encryption-key must be a base64 encoded 32-byte key (e.g. `openssl rand -base64 32`).");
        this.key = new SecretKeySpec(raw, "AES");
    }

    public byte[] encrypt(String plain) {
        try {
            byte[] iv = new byte[12];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return ByteBuffer.allocate(1 + iv.length + ct.length).put(KEY_ID).put(iv).put(ct).array();
        } catch (Exception e) { throw new IllegalStateException("Encryption failed", e); }
    }

    public String decrypt(byte[] blob) {
        try {
            ByteBuffer b = ByteBuffer.wrap(blob);
            if (b.get() != KEY_ID) throw new IllegalStateException("Unknown key id");
            byte[] iv = new byte[12];
            b.get(iv);
            byte[] ct = new byte[b.remaining()];
            b.get(ct);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
            return new String(c.doFinal(ct), StandardCharsets.UTF_8);
        } catch (IllegalStateException e) { throw e; }
        catch (Exception e) { throw new IllegalStateException("Decryption failed", e); }
    }
}

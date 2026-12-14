package com.coditas.visitortracker.privacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.coditas.visitortracker.common.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class FieldEncryptorTest {
    private static String key(int bytes, int seed) {
        byte[] k = new byte[bytes];
        new java.util.Random(seed).nextBytes(k);
        return Base64.getEncoder().encodeToString(k);
    }

    private static FieldEncryptor withKey(String base64) {
        return new FieldEncryptor(new AppProperties("http://x", 1, 1000, 1000, 1000, ".", base64, "secret", null, null));
    }

    private final FieldEncryptor enc = withKey(key(32, 1));

    @Test
    void roundTripIncludingUnicodeAndEmpty() {
        for (String plain : new String[]{"1234 5678 9012", "ABCDE1234F", "", "नमस्ते-ID-ü-😀", "x".repeat(10_000)})
            assertThat(enc.decrypt(enc.encrypt(plain))).isEqualTo(plain);
    }

    @Test
    void layoutIsKeyIdThenIvThenCiphertextWithTag() {
        byte[] blob = enc.encrypt("123456789012");
        assertThat(blob[0]).isEqualTo((byte) 1);
        assertThat(blob.length).isEqualTo(1 + 12 + "123456789012".length() + 16);
        assertThat(new String(blob, StandardCharsets.ISO_8859_1)).doesNotContain("123456789012");
    }

    @Test
    void everyEncryptionUsesAFreshIv() {
        byte[] a = enc.encrypt("same"), b = enc.encrypt("same");
        assertThat(a).isNotEqualTo(b);
        assertThat(Arrays.copyOfRange(a, 1, 13)).isNotEqualTo(Arrays.copyOfRange(b, 1, 13));
    }

    @Test
    void tamperingWithAnyByteIsDetected() {
        byte[] blob = enc.encrypt("123456789012");
        for (int i = 1; i < blob.length; i++) { // index 0 (key id) is checked separately
            byte[] bad = blob.clone();
            bad[i] ^= 0x01;
            int idx = i;
            assertThatThrownBy(() -> enc.decrypt(bad)).as("flipped byte " + idx).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void unknownKeyIdTruncatedAndEmptyBlobsFail() {
        byte[] blob = enc.encrypt("secret");
        byte[] otherKeyId = blob.clone();
        otherKeyId[0] = 2;
        assertThatThrownBy(() -> enc.decrypt(otherKeyId)).isInstanceOf(IllegalStateException.class).hasMessageContaining("key id");
        assertThatThrownBy(() -> enc.decrypt(Arrays.copyOf(blob, blob.length - 1))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> enc.decrypt(Arrays.copyOf(blob, 5))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> enc.decrypt(new byte[0])).isInstanceOf(RuntimeException.class);
    }

    @Test
    void aDifferentKeyCannotDecrypt() {
        byte[] blob = enc.encrypt("123456789012");
        FieldEncryptor other = withKey(key(32, 2));
        assertThatThrownBy(() -> other.decrypt(blob)).isInstanceOf(IllegalStateException.class).hasMessageContaining("Decryption failed");
    }

    @Test
    void theSameKeyInAnotherInstanceDecrypts() {
        assertThat(withKey(key(32, 1)).decrypt(enc.encrypt("portable"))).isEqualTo("portable");
    }

    @Test
    void aKeyOfTheWrongLengthFailsAtStartup() {
        for (int len : new int[]{0, 16, 24, 31, 33, 64})
            assertThatThrownBy(() -> withKey(key(len, 3))).as(len + " bytes").isInstanceOf(IllegalStateException.class).hasMessageContaining("32-byte");
    }

    @Test
    void aMissingOrMalformedKeyFailsAtStartup() {
        assertThatThrownBy(() -> withKey(null)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> withKey("")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> withKey("not base64 !!!")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theKeyIsTrimmedBeforeDecoding() {
        byte[] raw = new byte[32];
        new SecureRandom().nextBytes(raw);
        String k = Base64.getEncoder().encodeToString(raw);
        assertThat(withKey("  " + k + "\n").decrypt(withKey(k).encrypt("x"))).isEqualTo("x");
    }
}

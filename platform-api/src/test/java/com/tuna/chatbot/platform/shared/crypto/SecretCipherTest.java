package com.tuna.chatbot.platform.shared.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

    private static final String KEY = key(0);
    private static final String NEW_KEY = key(1);
    private static final String UNKNOWN_KEY = key(2);

    private final SecretCipher cipher = new SecretCipher(KEY);

    static String key(int seed) {
        byte[] raw = new byte[32];
        raw[0] = (byte) seed;
        return Base64.getEncoder().encodeToString(raw);
    }

    /** Định dạng trước CF-42: {@code v1:base64(nonce | ciphertext+tag)}, không AAD. */
    static String legacyV1(String base64Key, String plaintext) throws Exception {
        byte[] nonce = new byte[12];
        nonce[0] = 7;
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(
                Cipher.ENCRYPT_MODE,
                new SecretKeySpec(Base64.getDecoder().decode(base64Key), "AES"),
                new GCMParameterSpec(128, nonce));
        byte[] encrypted = c.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
        return "v1:"
                + Base64.getEncoder()
                        .encodeToString(ByteBuffer.allocate(12 + encrypted.length)
                                .put(nonce)
                                .put(encrypted)
                                .array());
    }

    @Test
    void roundTripsWithRandomNonceAndKeyId() {
        String a = cipher.encrypt("sk-test-123456789");
        String b = cipher.encrypt("sk-test-123456789");

        assertThat(cipher.activeKeyId()).matches("[0-9a-f]{8}");
        assertThat(a).startsWith("v2:" + cipher.activeKeyId() + ":").isNotEqualTo(b);
        assertThat(cipher.decrypt(a)).isEqualTo("sk-test-123456789");
        assertThat(cipher.decrypt(b)).isEqualTo("sk-test-123456789");
        assertThat(cipher.needsRotation(a)).isFalse();
    }

    @Test
    void keyIdIsStableAndDiffersPerKey() {
        assertThat(new SecretCipher(KEY).activeKeyId()).isEqualTo(cipher.activeKeyId());
        assertThat(new SecretCipher(NEW_KEY).activeKeyId()).isNotEqualTo(cipher.activeKeyId());
    }

    @Test
    void detectsTamperingAndWrongKey() {
        String stored = cipher.encrypt("secret");
        int sep = stored.lastIndexOf(':');
        byte[] raw = Base64.getDecoder().decode(stored.substring(sep + 1));
        raw[raw.length - 1] ^= 1;
        String tampered = stored.substring(0, sep + 1) + Base64.getEncoder().encodeToString(raw);

        assertThatThrownBy(() -> cipher.decrypt(tampered)).isInstanceOf(IllegalStateException.class);

        SecretCipher other = new SecretCipher(NEW_KEY);
        assertThatThrownBy(() -> other.decrypt(stored))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("kid=" + cipher.activeKeyId());
    }

    @Test
    void keyIdIsBoundToTheCiphertext() {
        // Cùng khoá nhưng gắn nhãn kid khác (khoá cũ có trong keyring) → AAD sai → từ chối.
        SecretCipher ring = new SecretCipher(NEW_KEY, List.of(KEY));
        String stored = ring.encrypt("secret");
        String relabelled = stored.replace(ring.activeKeyId(), cipher.activeKeyId());

        assertThatThrownBy(() -> ring.decrypt(relabelled)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rotationKeepsOldValuesReadableAndWritesWithTheNewKey() throws Exception {
        String underOldKey = cipher.encrypt("sk-old");
        String legacy = legacyV1(KEY, "sk-legacy");
        SecretCipher rotated = new SecretCipher(NEW_KEY, List.of(KEY));

        assertThat(rotated.decrypt(underOldKey)).isEqualTo("sk-old");
        assertThat(rotated.decrypt(legacy)).isEqualTo("sk-legacy");
        assertThat(rotated.needsRotation(underOldKey)).isTrue();
        assertThat(rotated.needsRotation(legacy)).isTrue();

        String rewritten = rotated.encrypt(rotated.decrypt(underOldKey));
        assertThat(rewritten).startsWith("v2:" + rotated.activeKeyId() + ":");
        assertThat(rotated.needsRotation(rewritten)).isFalse();
        assertThat(new SecretCipher(NEW_KEY).decrypt(rewritten)).isEqualTo("sk-old");
    }

    @Test
    void legacyValueEncryptedWithTheActiveKeyStillDecrypts() throws Exception {
        assertThat(cipher.decrypt(legacyV1(KEY, "sk-v1"))).isEqualTo("sk-v1");
        assertThat(cipher.needsRotation(legacyV1(KEY, "sk-v1"))).isTrue();
    }

    @Test
    void failsClearlyWhenTheOldKeyIsMissing() throws Exception {
        SecretCipher withoutOld = new SecretCipher(NEW_KEY);
        String legacy = legacyV1(UNKNOWN_KEY, "x");

        assertThatThrownBy(() -> withoutOld.decrypt(legacy)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> withoutOld.decrypt(cipher.encrypt("x")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PLATFORM_ENCRYPTION_PREVIOUS_KEYS");
    }

    @Test
    void recognisesStoredFormats() {
        assertThat(SecretCipher.isEncrypted(cipher.encrypt("x"))).isTrue();
        assertThat(SecretCipher.isEncrypted("v1:abc")).isTrue();
        assertThat(SecretCipher.isEncrypted("{\"X-Org\":\"1\"}")).isFalse();
        assertThat(SecretCipher.isEncrypted(null)).isFalse();
        assertThat(cipher.needsRotation("{}")).isFalse();
        assertThatThrownBy(() -> cipher.decrypt("plain")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> cipher.decrypt("v2:nokid")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void ignoresBlankAndDuplicatePreviousKeys() {
        SecretCipher ring = new SecretCipher(KEY, List.of("", " ", KEY));
        assertThat(ring.activeKeyId()).isEqualTo(cipher.activeKeyId());
    }

    @Test
    void rejectsKeysThatAreNot32BytesOrNotBase64() {
        String shortKey = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> new SecretCipher(shortKey)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SecretCipher(KEY, List.of(shortKey))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new SecretCipher("not base64!")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void hintNeverRevealsTheWholeSecret() {
        assertThat(SecretCipher.hint("sk-abcdefghijklmnop")).isEqualTo("sk-…mnop");
        assertThat(SecretCipher.hint("short")).isEqualTo("••••");
        assertThat(SecretCipher.hint(" ")).isNull();
    }
}

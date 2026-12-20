package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tuna.chatbot.platform.provider.ProviderSecretRotation;
import com.tuna.chatbot.platform.provider.domain.ProviderConnection;
import com.tuna.chatbot.platform.provider.internal.ProviderConnectionRepository;
import com.tuna.chatbot.platform.shared.crypto.SecretCipher;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Limit;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CF-42: xoay khoá trên DB thật. Khoá của context test ({@code app.encryption-key}) là {@link #TEST_KEY}; test xoay
 * sang {@link #NEW_KEY} rồi xoay ngược lại để không ảnh hưởng các lớp test khác dùng chung DB.
 */
class SecretRotationIntegrationTest extends IntegrationTestSupport {

    private static final String TEST_KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
    private static final String NEW_KEY = key(1);
    private static final String OLD_KEY = key(2);
    private static final String LOST_KEY = key(3);

    @Autowired
    ProviderConnectionRepository repository;

    @Autowired
    PlatformTransactionManager transactions;

    @Autowired
    ProviderSecretRotation startupRotation;

    @Test
    void reencryptsEverySecretWithTheNewKeyAndSkipsWhatItCannotRead() throws Exception {
        Session s = register("rotate-" + UUID.randomUUID() + "@example.com");
        UUID current = openAi(s, "sk-current-1234567890", Map.of("X-Org", "org-1"));
        UUID legacy = openAi(s, "sk-legacy-1234567890", Map.of());
        UUID lost = openAi(s, "sk-lost-1234567890", Map.of());
        UUID noSecret = UUID.fromString(idOf(postJson(
                s, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201)));
        // Dữ liệu từ trước CF-42: key v1 bằng khoá cũ, header còn dạng rõ; một key mà khoá đã bị mất.
        swapKey(legacy, legacyV1(OLD_KEY, "sk-legacy-1234567890"));
        swapHeaders(legacy, "{\"X-Plain\":\"p\"}");
        swapKey(lost, legacyV1(LOST_KEY, "sk-lost-1234567890"));
        String lostBefore = stored(lost).getApiKeyEncrypted();
        String noSecretHeaders = stored(noSecret).getExtraHeadersJson();

        SecretCipher ring = new SecretCipher(NEW_KEY, List.of(TEST_KEY, OLD_KEY));
        SecretCipher onlyNew = new SecretCipher(NEW_KEY);
        try {
            ProviderSecretRotation.Result result = rotation(ring).rotateAll();

            assertThat(result.failed()).contains(lost).doesNotContain(current, legacy, noSecret);
            String prefix = "v2:" + ring.activeKeyId() + ":";
            ProviderConnection a = stored(current);
            assertThat(a.getApiKeyEncrypted()).startsWith(prefix);
            assertThat(a.getExtraHeadersJson()).startsWith(prefix);
            assertThat(onlyNew.decrypt(a.getApiKeyEncrypted())).isEqualTo("sk-current-1234567890");
            assertThat(onlyNew.decrypt(a.getExtraHeadersJson())).contains("org-1");
            assertThatThrownBy(() -> new SecretCipher(TEST_KEY).decrypt(a.getApiKeyEncrypted()))
                    .isInstanceOf(IllegalStateException.class);

            ProviderConnection b = stored(legacy);
            assertThat(onlyNew.decrypt(b.getApiKeyEncrypted())).isEqualTo("sk-legacy-1234567890");
            assertThat(onlyNew.decrypt(b.getExtraHeadersJson())).isEqualTo("{\"X-Plain\":\"p\"}");
            assertThat(b.getApiKeyHint()).isEqualTo("sk-…7890");

            assertThat(stored(lost).getApiKeyEncrypted()).isEqualTo(lostBefore);
            assertThat(stored(noSecret).getExtraHeadersJson()).isEqualTo(noSecretHeaders);
            assertThat(repository.findIdsWithStaleSecrets(new UUID(0, 0), prefix + "%", Limit.of(10_000)))
                    .contains(lost)
                    .doesNotContain(current, legacy, noSecret);

            // Chạy lại: không còn gì để xoay với các kết nối đã xong.
            String rotatedKey = stored(current).getApiKeyEncrypted();
            ProviderSecretRotation.Result again = rotation(ring).rotateAll();
            assertThat(again.failed()).containsExactlyElementsOf(result.failed());
            assertThat(stored(current).getApiKeyEncrypted()).isEqualTo(rotatedKey);
        } finally {
            repository.deleteById(lost);
            rotation(new SecretCipher(TEST_KEY, List.of(NEW_KEY))).rotateAll();
        }
        // Đã xoay về khoá của context — service thật đọc được.
        assertThat(new SecretCipher(TEST_KEY).decrypt(stored(current).getApiKeyEncrypted()))
                .isEqualTo("sk-current-1234567890");
        assertThat(startupRotation.rotateAll().failed()).isEmpty();
    }

    @Test
    void compareAndSwapNeverOverwritesAValueChangedConcurrently() throws Exception {
        Session s = register("rotate-cas-" + UUID.randomUUID() + "@example.com");
        UUID id = openAi(s, "sk-user-set-1234567890", Map.of());
        String now = stored(id).getApiKeyEncrypted();

        int updated = new TransactionTemplate(transactions)
                .execute(tx -> repository.swapApiKey(id, "v2:stale:value", "v2:other:value"));

        assertThat(updated).isZero();
        assertThat(stored(id).getApiKeyEncrypted()).isEqualTo(now);
    }

    private ProviderSecretRotation rotation(SecretCipher cipher) {
        return new ProviderSecretRotation(repository, cipher, transactions);
    }

    private UUID openAi(Session s, String apiKey, Map<String, String> headers) throws Exception {
        return UUID.fromString(idOf(postJson(
                s,
                "/api/v1/provider-connections",
                Map.of(
                        "name",
                        "OpenAI " + UUID.randomUUID(),
                        "preset",
                        "openai",
                        "type",
                        "OPENAI_COMPATIBLE",
                        "baseUrl",
                        "https://api.openai.com/v1",
                        "apiKey",
                        apiKey,
                        "extraHeaders",
                        headers),
                201)));
    }

    private ProviderConnection stored(UUID id) {
        return repository.findById(id).orElseThrow();
    }

    private void swapKey(UUID id, String next) {
        String expected = stored(id).getApiKeyEncrypted();
        new TransactionTemplate(transactions).executeWithoutResult(tx -> repository.swapApiKey(id, expected, next));
    }

    private void swapHeaders(UUID id, String next) {
        String expected = stored(id).getExtraHeadersJson();
        new TransactionTemplate(transactions)
                .executeWithoutResult(tx -> repository.swapExtraHeaders(id, expected, next));
    }

    private static String key(int seed) {
        byte[] raw = new byte[32];
        raw[0] = (byte) seed;
        raw[31] = (byte) 0x5a;
        return Base64.getEncoder().encodeToString(raw);
    }

    /** Định dạng trước CF-42: {@code v1:base64(nonce | ciphertext+tag)}. */
    private static String legacyV1(String base64Key, String plaintext) throws Exception {
        byte[] nonce = new byte[12];
        nonce[11] = 3;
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
}

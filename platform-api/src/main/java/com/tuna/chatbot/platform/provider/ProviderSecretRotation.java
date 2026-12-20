package com.tuna.chatbot.platform.provider;

import com.tuna.chatbot.platform.provider.domain.ProviderConnection;
import com.tuna.chatbot.platform.provider.internal.ProviderConnectionRepository;
import com.tuna.chatbot.platform.shared.crypto.SecretCipher;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * CF-42: mã hoá lại API key / header bổ sung chưa dùng khoá đang dùng (v1, hoặc v2 với kid cũ; header còn dạng rõ
 * từ trước khi mã hoá). Mỗi kết nối một transaction, ghi bằng compare-and-swap nên an toàn khi nhiều instance cùng chạy
 * hoặc người dùng sửa kết nối giữa chừng. Bản ghi không giải mã được (thiếu khoá cũ) được bỏ qua và báo trong kết quả.
 */
@Component
public class ProviderSecretRotation {

    private static final Logger log = LoggerFactory.getLogger(ProviderSecretRotation.class);
    private static final int BATCH = 100;
    private static final UUID MIN_ID = new UUID(0, 0);

    /** {@code rotated}: kết nối đã mã hoá lại; {@code failed}: id kết nối không giải mã được bằng keyring hiện tại. */
    public record Result(int rotated, int skipped, List<UUID> failed) {}

    private final ProviderConnectionRepository repository;
    private final SecretCipher cipher;
    private final TransactionTemplate tx;

    @Autowired
    public ProviderSecretRotation(
            ProviderConnectionRepository repository, SecretCipher cipher, PlatformTransactionManager transactions) {
        this.repository = repository;
        this.cipher = cipher;
        this.tx = new TransactionTemplate(transactions);
    }

    public Result rotateAll() {
        String currentPrefix = "v2:" + cipher.activeKeyId() + ":%";
        int rotated = 0;
        int skipped = 0;
        List<UUID> failed = new ArrayList<>();
        UUID after = MIN_ID;
        while (true) {
            List<UUID> ids = repository.findIdsWithStaleSecrets(after, currentPrefix, Limit.of(BATCH));
            if (ids.isEmpty()) {
                break;
            }
            for (UUID id : ids) {
                try {
                    if (Boolean.TRUE.equals(tx.execute(status -> rotate(id)))) {
                        rotated++;
                    } else {
                        skipped++;
                    }
                } catch (IllegalStateException | IllegalArgumentException e) {
                    // Lỗi của SecretCipher: message chỉ có kid, không bao giờ chứa secret.
                    log.warn("CF-42: không mã hoá lại được kết nối {}: {}", id, e.getMessage());
                    failed.add(id);
                } catch (RuntimeException e) {
                    log.warn(
                            "CF-42: không mã hoá lại được kết nối {}: {}",
                            id,
                            e.getClass().getSimpleName());
                    failed.add(id);
                }
            }
            after = ids.getLast();
        }
        return new Result(rotated, skipped, List.copyOf(failed));
    }

    /** {@code false} khi giá trị đã bị đổi đồng thời (CAS không khớp) hoặc không còn gì để xoay. */
    private boolean rotate(UUID id) {
        ProviderConnection c = repository.findById(id).orElse(null);
        if (c == null) {
            return false;
        }
        boolean changed = false;
        String apiKey = c.getApiKeyEncrypted();
        if (apiKey != null && cipher.needsRotation(apiKey)) {
            changed = repository.swapApiKey(id, apiKey, cipher.encrypt(cipher.decrypt(apiKey))) == 1;
        }
        String headers = c.getExtraHeadersJson();
        if (headers != null && !headers.isBlank() && !headers.equals("{}") && needsRotationOrEncryption(headers)) {
            String plain = SecretCipher.isEncrypted(headers) ? cipher.decrypt(headers) : headers;
            changed |= repository.swapExtraHeaders(id, headers, cipher.encrypt(plain)) == 1;
        }
        return changed;
    }

    private boolean needsRotationOrEncryption(String stored) {
        return !SecretCipher.isEncrypted(stored) || cipher.needsRotation(stored);
    }
}

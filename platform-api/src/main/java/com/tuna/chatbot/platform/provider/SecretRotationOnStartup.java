package com.tuna.chatbot.platform.provider;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.crypto.SecretCipher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * CF-42: sau khi app sẵn sàng, mã hoá lại secret cũ bằng khoá đang dùng (luồng ảo — không chặn readiness). Tắt bằng
 * {@code PLATFORM_ENCRYPTION_REENCRYPT_ON_STARTUP=false}.
 */
@Component
class SecretRotationOnStartup {

    private static final Logger log = LoggerFactory.getLogger(SecretRotationOnStartup.class);

    private final ProviderSecretRotation rotation;
    private final SecretCipher cipher;
    private final boolean enabled;
    private final boolean hasPreviousKeys;

    SecretRotationOnStartup(ProviderSecretRotation rotation, SecretCipher cipher, AppProperties properties) {
        this.rotation = rotation;
        this.cipher = cipher;
        this.enabled = properties.encryptionReencryptOnStartup();
        this.hasPreviousKeys = !properties.encryptionPreviousKeys().isEmpty();
    }

    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        log.info("Khoá mã hoá secret đang dùng: kid={}", cipher.activeKeyId());
        if (enabled) {
            Thread.ofVirtual().name("secret-rotation").start(this::run);
        }
    }

    private void run() {
        try {
            ProviderSecretRotation.Result result = rotation.rotateAll();
            if (!result.failed().isEmpty()) {
                log.error(
                        "CF-42: {} kết nối KHÔNG giải mã được bằng keyring hiện tại — giữ khoá cũ trong "
                                + "PLATFORM_ENCRYPTION_PREVIOUS_KEYS: {}",
                        result.failed().size(),
                        result.failed());
                return;
            }
            if (result.rotated() > 0) {
                log.info("CF-42: đã mã hoá lại {} kết nối bằng khoá kid={}", result.rotated(), cipher.activeKeyId());
            }
            if (hasPreviousKeys && result.skipped() == 0) {
                log.info("CF-42: không còn secret nào dùng khoá cũ — có thể gỡ PLATFORM_ENCRYPTION_PREVIOUS_KEYS");
            }
        } catch (RuntimeException e) {
            log.error("CF-42: mã hoá lại secret thất bại: {}", e.getClass().getSimpleName());
        }
    }
}

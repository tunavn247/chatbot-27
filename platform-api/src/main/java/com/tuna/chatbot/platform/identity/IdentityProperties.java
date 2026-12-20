package com.tuna.chatbot.platform.identity;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * CF-03. {@code passwordResetTtl}: hạn của link đặt lại mật khẩu; {@code passwordResetCooldown}: khoảng tối thiểu giữa
 * hai email đặt lại cho cùng một tài khoản (chống spam hộp thư người khác).
 */
@ConfigurationProperties(prefix = "app.identity")
public record IdentityProperties(Duration passwordResetTtl, Duration passwordResetCooldown) {

    public IdentityProperties {
        passwordResetTtl = passwordResetTtl == null ? Duration.ofMinutes(30) : passwordResetTtl;
        passwordResetCooldown = passwordResetCooldown == null ? Duration.ofMinutes(1) : passwordResetCooldown;
    }
}

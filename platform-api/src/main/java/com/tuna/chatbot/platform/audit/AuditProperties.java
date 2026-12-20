package com.tuna.chatbot.platform.audit;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** CF-45. {@code retention}: bản ghi cũ hơn bị job hằng ngày xoá ({@code AUDIT_RETENTION}, mặc định 365 ngày). */
@ConfigurationProperties(prefix = "app.audit")
public record AuditProperties(Duration retention) {

    public AuditProperties {
        retention = retention == null ? Duration.ofDays(365) : retention;
        if (retention.isNegative() || retention.isZero()) {
            throw new IllegalArgumentException("app.audit.retention phải dương");
        }
    }
}

package com.tuna.chatbot.platform.apikey;

import com.tuna.chatbot.platform.shared.security.ApiKeyAuthenticator;
import com.tuna.chatbot.platform.shared.security.ApiKeyPrincipal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** CF-60: cài đặt {@link ApiKeyAuthenticator} — tra theo prefix, so băm hằng thời gian, bỏ khoá đã thu hồi. */
@Component
class ApiKeyAuthentication implements ApiKeyAuthenticator {

    /** {@code last_used_at} ghi tối đa mỗi phút một lần — tránh một UPDATE cho mỗi request. */
    private static final Duration TOUCH_INTERVAL = Duration.ofMinutes(1);

    private record Row(UUID id, UUID workspaceId, UUID assistantId, String secretHash, OffsetDateTime lastUsedAt) {}

    private final JdbcClient jdbc;
    private final Clock clock;

    ApiKeyAuthentication(JdbcClient jdbc, Optional<Clock> clock) {
        this.jdbc = jdbc;
        this.clock = clock.orElse(Clock.systemUTC());
    }

    @Override
    public Optional<ApiKeyPrincipal> authenticate(String rawKey) {
        Optional<String> prefix = ApiKeyFormat.prefixOf(rawKey);
        if (prefix.isEmpty()) {
            return Optional.empty();
        }
        Optional<Row> row =
                jdbc.sql("""
                        SELECT id, workspace_id, assistant_id, secret_hash, last_used_at
                        FROM api_keys WHERE prefix = :prefix AND revoked_at IS NULL
                        """).param("prefix", prefix.get()).query(Row.class).optional();
        if (row.isEmpty() || !ApiKeyFormat.matches(rawKey, row.get().secretHash())) {
            return Optional.empty();
        }
        Row key = row.get();
        Instant now = clock.instant();
        if (key.lastUsedAt() == null || key.lastUsedAt().toInstant().isBefore(now.minus(TOUCH_INTERVAL))) {
            jdbc.sql("UPDATE api_keys SET last_used_at = :now WHERE id = :id")
                    .param("now", OffsetDateTime.ofInstant(now, java.time.ZoneOffset.UTC))
                    .param("id", key.id())
                    .update();
        }
        return Optional.of(new ApiKeyPrincipal(key.id(), key.workspaceId(), key.assistantId()));
    }
}

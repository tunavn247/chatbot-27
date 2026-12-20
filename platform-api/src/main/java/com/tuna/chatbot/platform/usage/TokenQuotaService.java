package com.tuna.chatbot.platform.usage;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.conversation.AssistantReplySaved;
import com.tuna.chatbot.platform.conversation.ChatAdmission;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.text.NumberFormat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-16 (FR-15): hạn mức token câu trả lời theo workspace / tháng UTC.
 *
 * <ul>
 *   <li>Đếm: {@link AssistantReplySaved} (đồng bộ, cùng transaction với tin nhắn) cộng vào {@code usage_counters} —
 *       xoá hội thoại không làm giảm số đã dùng.
 *   <li>Chặn: {@link ChatAdmission} — đã dùng ≥ hạn mức ⇒ 429 {@code token_quota_exceeded} trước khi ghi gì. Hạn mức
 *       mềm: lượt đang chạy không bị cắt; nhiều lượt song song có thể vượt một chút.
 * </ul>
 */
@Service
public class TokenQuotaService implements ChatAdmission {

    public static final long MAX_LIMIT = 1_000_000_000_000L;

    /** {@code GET/PUT /usage/quota}. {@code remainingTokens} không âm; null khi không có hạn mức. */
    public record TokenQuota(
            String period,
            LocalDate periodStart,
            Instant resetsAt,
            Long monthlyTokenLimit,
            long assistantMessages,
            long inputTokens,
            long outputTokens,
            long usedTokens,
            Long remainingTokens,
            boolean exceeded) {}

    private record Counter(long assistantMessages, long inputTokens, long outputTokens) {
        static final Counter ZERO = new Counter(0, 0, 0);

        long used() {
            return inputTokens + outputTokens;
        }
    }

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AuditLog audit;

    public TokenQuotaService(JdbcClient jdbc, Optional<Clock> clock, AuditLog audit) {
        this.jdbc = jdbc;
        this.clock = clock.orElse(Clock.systemUTC());
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public TokenQuota quota(UUID workspaceId) {
        QuotaPeriod period = QuotaPeriod.of(clock.instant());
        return view(period, limit(workspaceId), counter(workspaceId, period));
    }

    /** {@code null} = bỏ hạn mức. */
    @Transactional
    public TokenQuota setLimit(UUID workspaceId, Long monthlyTokenLimit) {
        Long previous = limit(workspaceId);
        if (monthlyTokenLimit == null) {
            jdbc.sql("DELETE FROM token_quotas WHERE workspace_id = :ws")
                    .param("ws", workspaceId)
                    .update();
        } else {
            if (monthlyTokenLimit < 1 || monthlyTokenLimit > MAX_LIMIT) {
                throw ApiException.badRequest(
                        "invalid_token_limit", "Hạn mức phải từ 1 đến " + format(MAX_LIMIT) + " token");
            }
            jdbc.sql("""
                            INSERT INTO token_quotas (workspace_id, monthly_token_limit) VALUES (:ws, :limit)
                            ON CONFLICT (workspace_id)
                            DO UPDATE SET monthly_token_limit = EXCLUDED.monthly_token_limit, updated_at = now()
                            """)
                    .param("ws", workspaceId)
                    .param("limit", monthlyTokenLimit)
                    .update();
        }
        if (!java.util.Objects.equals(previous, monthlyTokenLimit)) {
            java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
            details.put("from", previous);
            details.put("to", monthlyTokenLimit);
            audit.record(workspaceId, "usage.quota_set", null, details);
        }
        return quota(workspaceId);
    }

    @Override
    @Transactional(readOnly = true)
    public void admit(UUID workspaceId) {
        Long limit = limit(workspaceId);
        if (limit == null) {
            return;
        }
        QuotaPeriod period = QuotaPeriod.of(clock.instant());
        if (counter(workspaceId, period).used() >= limit) {
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "token_quota_exceeded",
                    "Workspace đã dùng hết hạn mức " + format(limit) + " token của tháng "
                            + period.month().getMonthValue()
                            + "/" + period.month().getYear() + ". Hạn mức đặt lại vào "
                            + DAY.format(period.resetsAt().atZone(ZoneOffset.UTC)) + " (UTC); quản trị viên có thể nâng"
                            + " hạn mức ở trang Sử dụng & chi phí.");
        }
    }

    /** Cùng transaction với tin nhắn (listener đồng bộ): lỗi ở đây làm rollback cả tin nhắn — không lệch số. */
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void onReplySaved(AssistantReplySaved event) {
        jdbc.sql("""
                        INSERT INTO usage_counters (workspace_id, period, assistant_messages, input_tokens, output_tokens)
                        VALUES (:ws, :period, 1, :in, :out)
                        ON CONFLICT (workspace_id, period) DO UPDATE SET
                            assistant_messages = usage_counters.assistant_messages + 1,
                            input_tokens = usage_counters.input_tokens + EXCLUDED.input_tokens,
                            output_tokens = usage_counters.output_tokens + EXCLUDED.output_tokens,
                            updated_at = now()
                        """)
                .param("ws", event.workspaceId())
                .param("period", QuotaPeriod.of(clock.instant()).start())
                .param("in", Math.max(0, event.inputTokens()))
                .param("out", Math.max(0, event.outputTokens()))
                .update();
    }

    private Long limit(UUID workspaceId) {
        return jdbc.sql("SELECT monthly_token_limit FROM token_quotas WHERE workspace_id = :ws")
                .param("ws", workspaceId)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    private Counter counter(UUID workspaceId, QuotaPeriod period) {
        return jdbc.sql("""
                        SELECT assistant_messages, input_tokens, output_tokens FROM usage_counters
                        WHERE workspace_id = :ws AND period = :period
                        """)
                .param("ws", workspaceId)
                .param("period", period.start())
                .query((rs, i) -> new Counter(rs.getLong(1), rs.getLong(2), rs.getLong(3)))
                .optional()
                .orElse(Counter.ZERO);
    }

    private static TokenQuota view(QuotaPeriod period, Long limit, Counter counter) {
        long used = counter.used();
        return new TokenQuota(
                period.label(),
                period.start(),
                period.resetsAt(),
                limit,
                counter.assistantMessages(),
                counter.inputTokens(),
                counter.outputTokens(),
                used,
                limit == null ? null : Math.max(0, limit - used),
                limit != null && used >= limit);
    }

    private static String format(long value) {
        return NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN")).format(value);
    }
}

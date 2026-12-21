package com.tuna.chatbot.platform.conversation;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-15: API chỉ-đọc tổng hợp token của các câu trả lời (tin nhắn {@code ASSISTANT}) cho dashboard usage. Bảng
 * {@code messages}/{@code conversations} thuộc module này — module {@code usage} chỉ thấy {@link UsageRow}, không biết
 * schema.
 *
 * <p>Mỗi dòng là một nhóm (theo {@link UsageGrouping}) × model. Token NULL (lỗi trước khi có usage) tính là 0; mọi
 * {@code status} đều được đếm (câu trả lời bị dừng/lỗi vẫn có thể đã tiêu token).
 */
@Service
public class ConversationUsageQueries {

    /** Chiều nhóm ngoài model. */
    public enum UsageGrouping {
        /** Chỉ theo model ({@code key} rỗng). */
        NONE("''"),
        /** Ngày {@code yyyy-MM-dd} theo múi giờ được truyền vào. */
        DAY("to_char((m.created_at AT TIME ZONE :tz)::date, 'YYYY-MM-DD')"),
        /** Id trợ lý (dạng chuỗi). */
        ASSISTANT("c.assistant_id::text"),
        /**
         * Id người dùng sở hữu hội thoại; hội thoại qua khoá API (CF-60) ⇒ {@code api-key:<id>}; qua widget (CF-61) ⇒
         * {@code widget:<id widget>} (gộp mọi khách của widget).
         */
        USER("coalesce(c.user_id::text, 'api-key:' || c.api_key_id::text, 'widget:' || c.widget_id::text)");

        /** Biểu thức SQL cố định (không bao giờ ghép đầu vào người dùng). */
        private final String keyExpression;

        UsageGrouping(String keyExpression) {
            this.keyExpression = keyExpression;
        }
    }

    /** {@code model} null = câu trả lời không có usage (lỗi trước khi gọi model). */
    public record UsageRow(String key, String model, long assistantMessages, long inputTokens, long outputTokens) {}

    private final JdbcClient jdbc;

    public ConversationUsageQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * @param from mốc bắt đầu (bao gồm)
     * @param to mốc kết thúc (không bao gồm)
     * @param zone múi giờ để chia ngày (chỉ dùng với {@link UsageGrouping#DAY}); phải là id vùng IANA mà Postgres hiểu
     */
    @Transactional(readOnly = true)
    public List<UsageRow> aggregate(UUID workspaceId, Instant from, Instant to, UsageGrouping grouping, ZoneId zone) {
        String sql = """
                SELECT %s AS k, m.model AS model, count(*) AS messages,
                       COALESCE(sum(m.input_tokens), 0) AS input_tokens,
                       COALESCE(sum(m.output_tokens), 0) AS output_tokens
                FROM messages m
                JOIN conversations c ON c.id = m.conversation_id
                WHERE m.workspace_id = :ws AND c.workspace_id = :ws
                  AND m.role = 'ASSISTANT'
                  AND m.created_at >= :from AND m.created_at < :to
                GROUP BY 1, 2
                ORDER BY 1, 2
                """.formatted(grouping.keyExpression);
        JdbcClient.StatementSpec statement = jdbc.sql(sql)
                .param("ws", workspaceId)
                .param("from", OffsetDateTime.ofInstant(from, ZoneOffset.UTC))
                .param("to", OffsetDateTime.ofInstant(to, ZoneOffset.UTC));
        if (grouping == UsageGrouping.DAY) {
            statement = statement.param("tz", zone.getId());
        }
        return statement
                .query((rs, n) -> new UsageRow(
                        rs.getString("k"),
                        rs.getString("model"),
                        rs.getLong("messages"),
                        rs.getLong("input_tokens"),
                        rs.getLong("output_tokens")))
                .list();
    }
}

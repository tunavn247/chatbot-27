package com.tuna.chatbot.platform.conversation;

import com.tuna.chatbot.platform.assistant.PromptVersionService;
import com.tuna.chatbot.platform.assistant.PromptVersionService.PromptVersionView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-37: so sánh các phiên bản system prompt của một trợ lý trên câu trả lời thật — số câu trả lời, 👍/👎, fallback,
 * lỗi, token. Chỉ tính câu trả lời có ghi phiên bản (từ V13 trở đi).
 */
@Service
public class PromptVersionStats {

    public record VersionStats(
            UUID versionId,
            int version,
            boolean current,
            boolean experiment,
            long replies,
            long thumbsUp,
            long thumbsDown,
            long fallbacks,
            long failures,
            long inputTokens,
            long outputTokens) {}

    private record Row(
            UUID versionId,
            long replies,
            long thumbsUp,
            long thumbsDown,
            long fallbacks,
            long failures,
            long inputTokens,
            long outputTokens) {}

    private final JdbcClient jdbc;
    private final PromptVersionService versions;

    public PromptVersionStats(JdbcClient jdbc, PromptVersionService versions) {
        this.jdbc = jdbc;
        this.versions = versions;
    }

    /** Mọi phiên bản (kể cả chưa có câu trả lời), mới nhất trước. Trợ lý khác workspace ⇒ 404. */
    @Transactional(readOnly = true)
    public List<VersionStats> stats(UUID workspaceId, UUID assistantId) {
        var history = versions.history(workspaceId, assistantId);
        Map<UUID, Row> rows =
                jdbc.sql("""
                        SELECT m.prompt_version_id AS version_id,
                               count(*) AS replies,
                               COALESCE(sum(f.up), 0) AS thumbs_up,
                               COALESCE(sum(f.down), 0) AS thumbs_down,
                               count(*) FILTER (WHERE m.status = 'FALLBACK') AS fallbacks,
                               count(*) FILTER (WHERE m.status = 'FAILED') AS failures,
                               COALESCE(sum(m.input_tokens), 0) AS input_tokens,
                               COALESCE(sum(m.output_tokens), 0) AS output_tokens
                        FROM messages m
                        JOIN conversations c ON c.id = m.conversation_id
                        LEFT JOIN (
                            SELECT message_id,
                                   count(*) FILTER (WHERE rating = 'UP') AS up,
                                   count(*) FILTER (WHERE rating = 'DOWN') AS down
                            FROM message_feedback WHERE workspace_id = :ws GROUP BY message_id
                        ) f ON f.message_id = m.id
                        WHERE m.workspace_id = :ws AND c.workspace_id = :ws AND c.assistant_id = :assistant
                          AND m.role = 'ASSISTANT' AND m.prompt_version_id IS NOT NULL
                        GROUP BY m.prompt_version_id
                        """).param("ws", workspaceId).param("assistant", assistantId).query(Row.class).list().stream()
                        .collect(Collectors.toMap(Row::versionId, Function.identity()));
        UUID experiment =
                history.experiment() == null ? null : history.experiment().versionId();
        return history.versions().stream()
                .map(v -> view(v, rows.get(v.id()), v.id().equals(experiment)))
                .toList();
    }

    private static VersionStats view(PromptVersionView version, Row row, boolean experiment) {
        return row == null
                ? new VersionStats(version.id(), version.version(), version.current(), experiment, 0, 0, 0, 0, 0, 0, 0)
                : new VersionStats(
                        version.id(),
                        version.version(),
                        version.current(),
                        experiment,
                        row.replies(),
                        row.thumbsUp(),
                        row.thumbsDown(),
                        row.fallbacks(),
                        row.failures(),
                        row.inputTokens(),
                        row.outputTokens());
    }
}

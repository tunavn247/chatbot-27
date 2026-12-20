package com.tuna.chatbot.platform.assistant;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-37 (FR-34): phiên bản system prompt (ảnh chụp bất biến, đánh số theo trợ lý) + thử nghiệm A/B. Trợ lý trỏ tới
 * phiên bản đang dùng ({@code assistants.prompt_version_id}); khôi phục hay chọn bên thắng chỉ đổi con trỏ.
 *
 * <p>A/B: hội thoại <b>mới</b> nhận phiên bản B với xác suất {@code percent}%, gắn vào hội thoại để cả hội thoại dùng một
 * prompt. Trong lúc thử nghiệm không sửa / khôi phục prompt được (409) để hai nhánh so sánh được.
 */
@Service
public class PromptVersionService {

    public static final int MAX_PERCENT = 99;

    public record PromptVersionView(
            UUID id, int version, String systemPrompt, Instant createdAt, UUID createdBy, boolean current) {}

    public record Experiment(UUID versionId, int version, int percent) {}

    public record PromptHistory(UUID currentVersionId, Experiment experiment, List<PromptVersionView> versions) {}

    /** Prompt dùng cho một lượt chat và phiên bản của nó (null với trợ lý chưa có phiên bản — không xảy ra sau V13). */
    public record PromptChoice(UUID versionId, String systemPrompt) {}

    private record Row(UUID id, int version, String systemPrompt, OffsetDateTime createdAt, UUID createdBy) {}

    private record State(UUID current, UUID experiment, Integer percent, String name) {}

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final RandomGenerator random;

    public PromptVersionService(JdbcClient jdbc, AuditLog audit, Optional<RandomGenerator> random) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.random = random.orElseGet(SecureRandom::new);
    }

    @Transactional(readOnly = true)
    public PromptHistory history(UUID workspaceId, UUID assistantId) {
        State state = state(workspaceId, assistantId);
        List<PromptVersionView> versions =
                jdbc.sql("""
                        SELECT id, version, system_prompt, created_at, created_by FROM assistant_prompt_versions
                        WHERE assistant_id = :assistant ORDER BY version DESC
                        """).param("assistant", assistantId).query(Row.class).list().stream()
                        .map(r -> new PromptVersionView(
                                r.id(),
                                r.version(),
                                r.systemPrompt(),
                                r.createdAt().toInstant(),
                                r.createdBy(),
                                r.id().equals(state.current())))
                        .toList();
        return new PromptHistory(state.current(), experiment(state, versions), versions);
    }

    /**
     * Gọi trong transaction tạo/sửa trợ lý, sau khi đã flush hàng {@code assistants}. Prompt khác phiên bản đang dùng ⇒
     * phiên bản mới + trỏ tới nó; trùng ⇒ không làm gì.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    void recordPrompt(UUID workspaceId, UUID assistantId, String systemPrompt) {
        State state = state(workspaceId, assistantId);
        if (state.current() != null && systemPrompt.equals(prompt(state.current()))) {
            return;
        }
        if (state.experiment() != null) {
            throw experimentRunning();
        }
        int next = jdbc.sql(
                        "SELECT coalesce(max(version), 0) + 1 FROM assistant_prompt_versions WHERE assistant_id = :a")
                .param("a", assistantId)
                .query(Integer.class)
                .single();
        UUID id = Ids.newId();
        jdbc.sql("""
                        INSERT INTO assistant_prompt_versions (id, workspace_id, assistant_id, version, system_prompt, created_by)
                        VALUES (:id, :ws, :assistant, :version, :prompt, :createdBy)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("assistant", assistantId)
                .param("version", next)
                .param("prompt", systemPrompt)
                .param("createdBy", currentUserId())
                .update();
        point(assistantId, id, systemPrompt);
    }

    /** Dùng lại một phiên bản cũ (không tạo phiên bản mới). */
    @Transactional
    public PromptHistory restore(UUID workspaceId, UUID assistantId, UUID versionId) {
        State state = state(workspaceId, assistantId);
        if (state.experiment() != null) {
            throw experimentRunning();
        }
        Row target = version(assistantId, versionId);
        if (!versionId.equals(state.current())) {
            Integer from = versionNumber(state.current());
            point(assistantId, versionId, target.systemPrompt());
            audit.record(
                    workspaceId,
                    "assistant.prompt_restored",
                    AuditTarget.of("assistant", assistantId, state.name()),
                    details("fromVersion", from, "toVersion", target.version()));
        }
        return history(workspaceId, assistantId);
    }

    @Transactional
    public PromptHistory startExperiment(UUID workspaceId, UUID assistantId, UUID versionId, int percent) {
        if (percent < 1 || percent > MAX_PERCENT) {
            throw ApiException.badRequest("invalid_percent", "Tỉ lệ phải từ 1 đến " + MAX_PERCENT + "%");
        }
        State state = state(workspaceId, assistantId);
        Row variant = version(assistantId, versionId);
        if (versionId.equals(state.current())) {
            throw ApiException.badRequest("experiment_same_version", "Phiên bản B phải khác phiên bản đang dùng (A)");
        }
        jdbc.sql("UPDATE assistants SET experiment_version_id = :v, experiment_percent = :p WHERE id = :id")
                .param("v", versionId)
                .param("p", percent)
                .param("id", assistantId)
                .update();
        audit.record(
                workspaceId,
                "assistant.experiment_started",
                AuditTarget.of("assistant", assistantId, state.name()),
                details("versionA", versionNumber(state.current()), "versionB", variant.version(), "percent", percent));
        return history(workspaceId, assistantId);
    }

    /** {@code adopt} ⇒ B thành phiên bản đang dùng; ngược lại giữ A. */
    @Transactional
    public PromptHistory endExperiment(UUID workspaceId, UUID assistantId, boolean adopt) {
        State state = state(workspaceId, assistantId);
        if (state.experiment() == null) {
            throw ApiException.conflict("no_experiment", "Trợ lý không có thử nghiệm A/B nào đang chạy");
        }
        Row variant = version(assistantId, state.experiment());
        jdbc.sql("UPDATE assistants SET experiment_version_id = NULL, experiment_percent = NULL WHERE id = :id")
                .param("id", assistantId)
                .update();
        if (adopt) {
            point(assistantId, variant.id(), variant.systemPrompt());
        }
        audit.record(
                workspaceId,
                "assistant.experiment_ended",
                AuditTarget.of("assistant", assistantId, state.name()),
                details("versionB", variant.version(), "adopted", adopt));
        return history(workspaceId, assistantId);
    }

    /**
     * Chọn prompt cho một lượt chat. Hội thoại mới: B với xác suất {@code percent}% khi đang thử nghiệm, còn lại phiên
     * bản đang dùng. Hội thoại cũ: giữ phiên bản đã gắn nếu nó vẫn là A hoặc B đang chạy; không thì phiên bản đang dùng.
     */
    @Transactional(readOnly = true)
    public PromptChoice choose(UUID workspaceId, UUID assistantId, UUID pinnedVersionId, boolean newConversation) {
        State state = state(workspaceId, assistantId);
        UUID chosen;
        if (newConversation) {
            chosen = state.experiment() != null && random.nextInt(100) < state.percent()
                    ? state.experiment()
                    : state.current();
        } else if (pinnedVersionId != null
                && (pinnedVersionId.equals(state.current()) || pinnedVersionId.equals(state.experiment()))) {
            chosen = pinnedVersionId;
        } else {
            chosen = state.current();
        }
        return chosen == null ? null : new PromptChoice(chosen, prompt(chosen));
    }

    // ---------------------------------------------------------------------------------------------------------------

    private State state(UUID workspaceId, UUID assistantId) {
        return jdbc.sql("""
                        SELECT prompt_version_id AS "current", experiment_version_id AS experiment, experiment_percent AS percent, name
                        FROM assistants
                        WHERE id = :id AND workspace_id = :ws
                        """)
                .param("id", assistantId)
                .param("ws", workspaceId)
                .query(State.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("trợ lý"));
    }

    private Row version(UUID assistantId, UUID versionId) {
        return jdbc.sql("""
                        SELECT id, version, system_prompt, created_at, created_by FROM assistant_prompt_versions
                        WHERE id = :id AND assistant_id = :assistant
                        """)
                .param("id", versionId)
                .param("assistant", assistantId)
                .query(Row.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("phiên bản prompt"));
    }

    private String prompt(UUID versionId) {
        return jdbc.sql("SELECT system_prompt FROM assistant_prompt_versions WHERE id = :id")
                .param("id", versionId)
                .query(String.class)
                .single();
    }

    private Integer versionNumber(UUID versionId) {
        return versionId == null
                ? null
                : jdbc.sql("SELECT version FROM assistant_prompt_versions WHERE id = :id")
                        .param("id", versionId)
                        .query(Integer.class)
                        .single();
    }

    /** Trỏ trợ lý tới phiên bản + đồng bộ cột {@code system_prompt} (nguồn của snapshot chat và form sửa). */
    private void point(UUID assistantId, UUID versionId, String systemPrompt) {
        jdbc.sql("UPDATE assistants SET prompt_version_id = :v, system_prompt = :p, updated_at = now() WHERE id = :id")
                .param("v", versionId)
                .param("p", systemPrompt)
                .param("id", assistantId)
                .update();
    }

    private static Experiment experiment(State state, List<PromptVersionView> versions) {
        if (state.experiment() == null) {
            return null;
        }
        int number = versions.stream()
                .filter(v -> v.id().equals(state.experiment()))
                .mapToInt(PromptVersionView::version)
                .findFirst()
                .orElse(0);
        return new Experiment(state.experiment(), number, state.percent());
    }

    private static ApiException experimentRunning() {
        return ApiException.conflict(
                "experiment_running", "Đang chạy thử nghiệm A/B — kết thúc thử nghiệm trước khi đổi system prompt");
    }

    /** Map.of không nhận null (phiên bản A có thể null nếu dữ liệu cũ). */
    private static Map<String, Object> details(Object... pairs) {
        Map<String, Object> map = new java.util.LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] != null) {
                map.put((String) pairs[i], pairs[i + 1]);
            }
        }
        return map;
    }

    private static UUID currentUserId() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            try {
                return UUID.fromString(jwt.getSubject());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
    }
}

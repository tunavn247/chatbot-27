package com.tuna.chatbot.platform.apikey;

import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantView;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.identity.IdentityService;
import com.tuna.chatbot.platform.identity.IdentityService.UserInfo;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-60 (FR-46): khoá API cho tích hợp server-to-server. Mỗi khoá gắn với MỘT trợ lý; bí mật chỉ trả lúc tạo, DB giữ
 * SHA-256. Thu hồi = {@code revoked_at} (giữ hàng cho nhật ký, usage).
 */
@Service
public class ApiKeyService {

    /** Số khoá còn hiệu lực tối đa mỗi workspace. */
    public static final int MAX_ACTIVE_KEYS = 50;

    public static final int MAX_NAME_LENGTH = 100;

    public record ApiKeyView(
            UUID id,
            String name,
            String prefix,
            UUID assistantId,
            String assistantName,
            Instant createdAt,
            Instant lastUsedAt,
            Instant revokedAt,
            String createdBy) {}

    /** {@code secret} chỉ xuất hiện trong response tạo khoá. */
    public record CreatedApiKey(ApiKeyView apiKey, String secret) {}

    private record Row(
            UUID id,
            String name,
            String prefix,
            UUID assistantId,
            UUID createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime lastUsedAt,
            OffsetDateTime revokedAt) {}

    private static final String SELECT = """
            SELECT id, name, prefix, assistant_id, created_by, created_at, last_used_at, revoked_at FROM api_keys
            """;

    private final JdbcClient jdbc;
    private final AssistantService assistants;
    private final IdentityService identity;
    private final AuditLog audit;

    public ApiKeyService(JdbcClient jdbc, AssistantService assistants, IdentityService identity, AuditLog audit) {
        this.jdbc = jdbc;
        this.assistants = assistants;
        this.identity = identity;
        this.audit = audit;
    }

    /** Khoá còn hiệu lực trước, mới nhất trước. */
    @Transactional(readOnly = true)
    public List<ApiKeyView> list(UUID workspaceId) {
        List<Row> rows =
                jdbc.sql(SELECT + """
                        WHERE workspace_id = :ws ORDER BY (revoked_at IS NOT NULL), created_at DESC
                        """).param("ws", workspaceId).query(Row.class).list();
        Map<UUID, String> assistantNames =
                assistants.list(workspaceId).stream().collect(Collectors.toMap(AssistantView::id, AssistantView::name));
        Map<UUID, UserInfo> creators = identity.users(rows.stream()
                .map(Row::createdBy)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        return rows.stream()
                .map(row -> view(row, assistantNames.get(row.assistantId()), creators.get(row.createdBy())))
                .toList();
    }

    @Transactional
    public CreatedApiKey create(UUID workspaceId, UUID createdBy, String name, UUID assistantId) {
        String clean = name == null ? "" : name.replaceAll("\\s+", " ").strip();
        if (clean.isEmpty() || clean.length() > MAX_NAME_LENGTH) {
            throw ApiException.badRequest("invalid_name", "Tên khoá phải dài từ 1 đến " + MAX_NAME_LENGTH + " ký tự");
        }
        AssistantView assistant = assistants.get(workspaceId, assistantId); // 404 nếu không thuộc workspace
        // Khoá hàng workspace để đếm + chèn không bị chen ngang (giới hạn chính xác dưới tải song song).
        jdbc.sql("SELECT id FROM workspaces WHERE id = :ws FOR UPDATE")
                .param("ws", workspaceId)
                .query(UUID.class)
                .single();
        long active = jdbc.sql("SELECT count(*) FROM api_keys WHERE workspace_id = :ws AND revoked_at IS NULL")
                .param("ws", workspaceId)
                .query(Long.class)
                .single();
        if (active >= MAX_ACTIVE_KEYS) {
            throw ApiException.badRequest(
                    "api_key_limit_reached",
                    "Workspace đã có " + MAX_ACTIVE_KEYS + " khoá đang hoạt động. Thu hồi khoá không dùng trước.");
        }
        ApiKeyFormat.Generated key = ApiKeyFormat.generate();
        UUID id = Ids.newId();
        jdbc.sql("""
                        INSERT INTO api_keys (id, workspace_id, assistant_id, name, prefix, secret_hash, created_by)
                        VALUES (:id, :ws, :assistant, :name, :prefix, :hash, :createdBy)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("assistant", assistantId)
                .param("name", clean)
                .param("prefix", key.prefix())
                .param("hash", key.hash())
                .param("createdBy", createdBy)
                .update();
        audit.record(
                workspaceId,
                "api_key.created",
                target(id, clean),
                Map.of(
                        "assistantId",
                        assistantId.toString(),
                        "assistantName",
                        assistant.name(),
                        "prefix",
                        key.prefix()));
        Row row = find(workspaceId, id);
        UserInfo creator = identity.users(List.of(createdBy)).get(createdBy);
        return new CreatedApiKey(view(row, assistant.name(), creator), key.raw());
    }

    /** Idempotent: khoá đã thu hồi ⇒ không làm gì (không ghi nhật ký lần nữa). */
    @Transactional
    public void revoke(UUID workspaceId, UUID id) {
        Row row = find(workspaceId, id);
        if (row.revokedAt() != null) {
            return;
        }
        jdbc.sql("UPDATE api_keys SET revoked_at = now() WHERE id = :id AND revoked_at IS NULL")
                .param("id", id)
                .update();
        audit.record(workspaceId, "api_key.revoked", target(id, row.name()), Map.of("prefix", row.prefix()));
    }

    /** Tên khoá theo id (cả khoá đã thu hồi) — nhãn cho dashboard usage. */
    @Transactional(readOnly = true)
    public Map<UUID, String> names(UUID workspaceId, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        record Name(UUID id, String name) {}
        return jdbc
                .sql("SELECT id, name FROM api_keys WHERE workspace_id = :ws AND id IN (:ids)")
                .param("ws", workspaceId)
                .param("ids", ids)
                .query(Name.class)
                .list()
                .stream()
                .collect(Collectors.toMap(Name::id, Name::name));
    }

    /** Trợ lý gắn với khoá (đọc công khai qua khoá). */
    @Transactional(readOnly = true)
    public AssistantView assistant(UUID workspaceId, UUID assistantId) {
        return assistants.get(workspaceId, assistantId);
    }

    private Row find(UUID workspaceId, UUID id) {
        return jdbc.sql(SELECT + " WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", id)
                .query(Row.class)
                .optional()
                .orElseThrow(() -> ApiException.notFound("khoá API"));
    }

    private static AuditTarget target(UUID id, String name) {
        return AuditTarget.of("api_key", id, name);
    }

    private static ApiKeyView view(Row row, String assistantName, UserInfo creator) {
        Function<OffsetDateTime, Instant> instant = t -> t == null ? null : t.toInstant();
        return new ApiKeyView(
                row.id(),
                row.name(),
                row.prefix(),
                row.assistantId(),
                assistantName,
                instant.apply(row.createdAt()),
                instant.apply(row.lastUsedAt()),
                instant.apply(row.revokedAt()),
                creator == null ? null : creator.email());
    }
}

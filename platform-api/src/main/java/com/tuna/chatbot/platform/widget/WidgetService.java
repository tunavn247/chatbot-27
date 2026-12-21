package com.tuna.chatbot.platform.widget;

import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantView;
import com.tuna.chatbot.platform.audit.AuditDiff;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.identity.IdentityService;
import com.tuna.chatbot.platform.identity.IdentityService.UserInfo;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-61 (FR-46): widget chat nhúng web. Khoá công khai + danh sách origin được phép; khách ẩn danh nhận token riêng (DB
 * giữ SHA-256). Tắt widget = {@code disabled_at} (không đảo ngược; giữ hội thoại cho usage và nhật ký).
 */
@Service
public class WidgetService {

    public static final int MAX_ACTIVE_WIDGETS = 20;
    public static final int MAX_ORIGINS = 20;
    public static final int MAX_NAME_LENGTH = 100;
    public static final int MAX_TITLE_LENGTH = 100;
    public static final int MAX_WELCOME_LENGTH = 500;
    public static final String DEFAULT_COLOR = "#2563eb";
    private static final Pattern COLOR = Pattern.compile("^#[0-9a-f]{6}$");

    public record WidgetView(
            UUID id,
            String name,
            UUID assistantId,
            String assistantName,
            String publicKey,
            List<String> allowedOrigins,
            String title,
            String welcomeMessage,
            String color,
            Instant createdAt,
            String createdBy,
            Instant disabledAt) {}

    public record WidgetCommand(
            String name,
            UUID assistantId,
            List<String> allowedOrigins,
            String title,
            String welcomeMessage,
            String color) {}

    /** Widget đang hoạt động, tra theo khoá công khai — dùng cho API công khai. */
    public record ActiveWidget(
            UUID id,
            UUID workspaceId,
            UUID assistantId,
            String name,
            Set<String> allowedOrigins,
            String title,
            String welcomeMessage,
            String color) {

        public boolean allows(String origin) {
            return WidgetFormat.normalizeOrigin(origin)
                    .map(allowedOrigins::contains)
                    .orElse(false);
        }
    }

    public record PublicConfig(String title, String welcomeMessage, String color, String assistantName) {}

    private record Row(
            UUID id,
            UUID workspaceId,
            UUID assistantId,
            String name,
            String publicKey,
            List<String> allowedOrigins,
            String title,
            String welcomeMessage,
            String color,
            UUID createdBy,
            OffsetDateTime createdAt,
            OffsetDateTime disabledAt) {}

    /** Trường so sánh cho nhật ký {@code widget.updated} (chỉ tên trường đổi, không giá trị). */
    public record Editable(
            String name,
            UUID assistantId,
            List<String> allowedOrigins,
            String title,
            String welcomeMessage,
            String color) {}

    private static final String SELECT = """
            SELECT id, workspace_id, assistant_id, name, public_key, allowed_origins, title, welcome_message, color,
                   created_by, created_at, disabled_at
            FROM chat_widgets
            """;

    private static final RowMapper<Row> ROW = (rs, n) -> new Row(
            rs.getObject("id", UUID.class),
            rs.getObject("workspace_id", UUID.class),
            rs.getObject("assistant_id", UUID.class),
            rs.getString("name"),
            rs.getString("public_key"),
            strings(rs, "allowed_origins"),
            rs.getString("title"),
            rs.getString("welcome_message"),
            rs.getString("color"),
            rs.getObject("created_by", UUID.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("disabled_at", OffsetDateTime.class));

    private final JdbcClient jdbc;
    private final AssistantService assistants;
    private final IdentityService identity;
    private final AuditLog audit;

    public WidgetService(JdbcClient jdbc, AssistantService assistants, IdentityService identity, AuditLog audit) {
        this.jdbc = jdbc;
        this.assistants = assistants;
        this.identity = identity;
        this.audit = audit;
    }

    // ------------------------------------------------------------------ quản trị

    /** Đang hoạt động trước, mới nhất trước. */
    @Transactional(readOnly = true)
    public List<WidgetView> list(UUID workspaceId) {
        List<Row> rows = jdbc.sql(
                        SELECT + " WHERE workspace_id = :ws ORDER BY (disabled_at IS NOT NULL), created_at DESC")
                .param("ws", workspaceId)
                .query(ROW)
                .list();
        Map<UUID, String> assistantNames =
                assistants.list(workspaceId).stream().collect(Collectors.toMap(AssistantView::id, AssistantView::name));
        Map<UUID, UserInfo> creators = identity.users(rows.stream()
                .map(Row::createdBy)
                .filter(Objects::nonNull)
                .distinct()
                .toList());
        return rows.stream()
                .map(r -> view(r, assistantNames.get(r.assistantId()), creators.get(r.createdBy())))
                .toList();
    }

    @Transactional
    public WidgetView create(UUID workspaceId, UUID createdBy, WidgetCommand command) {
        Editable clean = validate(workspaceId, command);
        jdbc.sql("SELECT id FROM workspaces WHERE id = :ws FOR UPDATE")
                .param("ws", workspaceId)
                .query(UUID.class)
                .single();
        long active = jdbc.sql("SELECT count(*) FROM chat_widgets WHERE workspace_id = :ws AND disabled_at IS NULL")
                .param("ws", workspaceId)
                .query(Long.class)
                .single();
        if (active >= MAX_ACTIVE_WIDGETS) {
            throw ApiException.badRequest(
                    "widget_limit_reached",
                    "Workspace đã có " + MAX_ACTIVE_WIDGETS + " widget đang hoạt động. Tắt widget không dùng trước.");
        }
        UUID id = Ids.newId();
        jdbc.sql("""
                        INSERT INTO chat_widgets (id, workspace_id, assistant_id, name, public_key, allowed_origins,
                                                  title, welcome_message, color, created_by)
                        VALUES (:id, :ws, :assistant, :name, :key, :origins, :title, :welcome, :color, :createdBy)
                        """)
                .param("id", id)
                .param("ws", workspaceId)
                .param("assistant", clean.assistantId())
                .param("name", clean.name())
                .param("key", WidgetFormat.newPublicKey())
                .param("origins", clean.allowedOrigins().toArray(String[]::new))
                .param("title", clean.title())
                .param("welcome", clean.welcomeMessage())
                .param("color", clean.color())
                .param("createdBy", createdBy)
                .update();
        Row row = find(workspaceId, id);
        audit.record(
                workspaceId,
                "widget.created",
                target(id, clean.name()),
                Map.of("assistantId", clean.assistantId().toString(), "origins", clean.allowedOrigins()));
        return view(
                row,
                assistants.get(workspaceId, row.assistantId()).name(),
                identity.users(List.of(createdBy)).get(createdBy));
    }

    @Transactional
    public WidgetView update(UUID workspaceId, UUID id, WidgetCommand command) {
        Row row = find(workspaceId, id);
        if (row.disabledAt() != null) {
            throw ApiException.conflict("widget_disabled", "Widget đã tắt — tạo widget mới");
        }
        Editable clean = validate(workspaceId, command);
        jdbc.sql("""
                        UPDATE chat_widgets SET assistant_id = :assistant, name = :name, allowed_origins = :origins,
                               title = :title, welcome_message = :welcome, color = :color, updated_at = now()
                        WHERE id = :id
                        """)
                .param("assistant", clean.assistantId())
                .param("name", clean.name())
                .param("origins", clean.allowedOrigins().toArray(String[]::new))
                .param("title", clean.title())
                .param("welcome", clean.welcomeMessage())
                .param("color", clean.color())
                .param("id", id)
                .update();
        List<String> changed = AuditDiff.changedFields(editable(row), clean, Set.of());
        if (!changed.isEmpty()) {
            audit.record(workspaceId, "widget.updated", target(id, clean.name()), Map.of("changed", changed));
        }
        Row updated = find(workspaceId, id);
        return view(
                updated,
                assistants.get(workspaceId, updated.assistantId()).name(),
                updated.createdBy() == null
                        ? null
                        : identity.users(List.of(updated.createdBy())).get(updated.createdBy()));
    }

    /** Idempotent: widget đã tắt ⇒ không làm gì. */
    @Transactional
    public void disable(UUID workspaceId, UUID id) {
        Row row = find(workspaceId, id);
        if (row.disabledAt() != null) {
            return;
        }
        jdbc.sql("UPDATE chat_widgets SET disabled_at = now(), updated_at = now() WHERE id = :id")
                .param("id", id)
                .update();
        audit.record(workspaceId, "widget.disabled", target(id, row.name()), Map.of());
    }

    /** Tên widget theo id (cả widget đã tắt) — nhãn cho dashboard usage. */
    @Transactional(readOnly = true)
    public Map<UUID, String> names(UUID workspaceId, Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return Map.of();
        }
        record Name(UUID id, String name) {}
        return jdbc
                .sql("SELECT id, name FROM chat_widgets WHERE workspace_id = :ws AND id IN (:ids)")
                .param("ws", workspaceId)
                .param("ids", ids)
                .query(Name.class)
                .list()
                .stream()
                .collect(Collectors.toMap(Name::id, Name::name));
    }

    // ------------------------------------------------------------------ công khai

    /** Widget đang hoạt động theo khoá công khai; khoá sai định dạng / lạ / đã tắt ⇒ rỗng. */
    @Transactional(readOnly = true)
    public Optional<ActiveWidget> active(String publicKey) {
        if (!WidgetFormat.isPublicKey(publicKey)) {
            return Optional.empty();
        }
        return jdbc.sql(SELECT + " WHERE public_key = :key AND disabled_at IS NULL")
                .param("key", publicKey)
                .query(ROW)
                .optional()
                .map(r -> new ActiveWidget(
                        r.id(),
                        r.workspaceId(),
                        r.assistantId(),
                        r.name(),
                        Set.copyOf(r.allowedOrigins()),
                        r.title(),
                        r.welcomeMessage(),
                        r.color()));
    }

    @Transactional(readOnly = true)
    public PublicConfig config(ActiveWidget widget) {
        String assistantName =
                assistants.get(widget.workspaceId(), widget.assistantId()).name();
        return new PublicConfig(
                widget.title() == null ? assistantName : widget.title(),
                widget.welcomeMessage(),
                widget.color(),
                assistantName);
    }

    /** Phiên khách mới ⇒ token (trả đúng một lần; DB chỉ giữ băm). */
    @Transactional
    public String newVisitor(ActiveWidget widget) {
        String token = WidgetFormat.newVisitorToken();
        jdbc.sql("""
                        INSERT INTO widget_visitors (id, widget_id, workspace_id, token_hash)
                        VALUES (:id, :widget, :ws, :hash)
                        """)
                .param("id", Ids.newId())
                .param("widget", widget.id())
                .param("ws", widget.workspaceId())
                .param("hash", WidgetFormat.hash(token))
                .update();
        return token;
    }

    /** Id khách của token thuộc đúng widget; sai / của widget khác ⇒ 401. Ghi {@code last_seen_at} tối đa mỗi phút. */
    @Transactional
    public UUID visitor(ActiveWidget widget, String token) {
        String hash = WidgetFormat.visitorHash(token).orElseThrow(WidgetService::invalidVisitor);
        UUID id = jdbc.sql("SELECT id FROM widget_visitors WHERE token_hash = :hash AND widget_id = :widget")
                .param("hash", hash)
                .param("widget", widget.id())
                .query(UUID.class)
                .optional()
                .orElseThrow(WidgetService::invalidVisitor);
        jdbc.sql("""
                        UPDATE widget_visitors SET last_seen_at = now()
                        WHERE id = :id AND last_seen_at < now() - interval '1 minute'
                        """).param("id", id).update();
        return id;
    }

    // ------------------------------------------------------------------ helpers

    private Editable validate(UUID workspaceId, WidgetCommand c) {
        String name = squash(c.name());
        if (name == null || name.length() > MAX_NAME_LENGTH) {
            throw ApiException.badRequest("invalid_name", "Tên widget phải dài từ 1 đến " + MAX_NAME_LENGTH + " ký tự");
        }
        if (c.assistantId() == null) {
            throw ApiException.badRequest("assistant_required", "Chọn trợ lý cho widget");
        }
        assistants.get(workspaceId, c.assistantId()); // 404 nếu không thuộc workspace
        List<String> input = c.allowedOrigins() == null ? List.of() : c.allowedOrigins();
        Set<String> origins = new LinkedHashSet<>();
        for (String raw : input) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            origins.add(WidgetFormat.normalizeOrigin(raw)
                    .orElseThrow(() -> ApiException.badRequest(
                            "invalid_origin",
                            "Origin không hợp lệ: \"" + raw.strip()
                                    + "\" — dạng https://ten-mien[:cổng], không có đường dẫn")));
        }
        if (origins.isEmpty() || origins.size() > MAX_ORIGINS) {
            throw ApiException.badRequest(
                    "invalid_origin", "Cần từ 1 đến " + MAX_ORIGINS + " origin được phép nhúng widget");
        }
        String title = squash(c.title());
        if (title != null && title.length() > MAX_TITLE_LENGTH) {
            throw ApiException.badRequest("invalid_title", "Tiêu đề tối đa " + MAX_TITLE_LENGTH + " ký tự");
        }
        String welcome = c.welcomeMessage() == null || c.welcomeMessage().isBlank()
                ? null
                : c.welcomeMessage().strip();
        if (welcome != null && welcome.length() > MAX_WELCOME_LENGTH) {
            throw ApiException.badRequest(
                    "invalid_welcome_message", "Lời chào tối đa " + MAX_WELCOME_LENGTH + " ký tự");
        }
        String color = c.color() == null || c.color().isBlank()
                ? DEFAULT_COLOR
                : c.color().strip().toLowerCase(Locale.ROOT);
        if (!COLOR.matcher(color).matches()) {
            throw ApiException.badRequest("invalid_color", "Màu phải có dạng #rrggbb");
        }
        return new Editable(name, c.assistantId(), new ArrayList<>(origins), title, welcome, color);
    }

    private static String squash(String value) {
        if (value == null) {
            return null;
        }
        String clean = value.replaceAll("\\s+", " ").strip();
        return clean.isEmpty() ? null : clean;
    }

    private Row find(UUID workspaceId, UUID id) {
        return jdbc.sql(SELECT + " WHERE workspace_id = :ws AND id = :id")
                .param("ws", workspaceId)
                .param("id", id)
                .query(ROW)
                .optional()
                .orElseThrow(() -> ApiException.notFound("widget"));
    }

    private static Editable editable(Row r) {
        return new Editable(r.name(), r.assistantId(), r.allowedOrigins(), r.title(), r.welcomeMessage(), r.color());
    }

    private static AuditTarget target(UUID id, String name) {
        return AuditTarget.of("widget", id, name);
    }

    private static ApiException invalidVisitor() {
        return ApiException.unauthorized("invalid_visitor_token", "Phiên trò chuyện không hợp lệ — tải lại trang");
    }

    private static List<String> strings(ResultSet rs, String column) throws SQLException {
        Array array = rs.getArray(column);
        return array == null ? List.of() : List.of((String[]) array.getArray());
    }

    private static WidgetView view(Row r, String assistantName, UserInfo creator) {
        return new WidgetView(
                r.id(),
                r.name(),
                r.assistantId(),
                assistantName,
                r.publicKey(),
                r.allowedOrigins(),
                r.title(),
                r.welcomeMessage(),
                r.color(),
                r.createdAt().toInstant(),
                creator == null ? null : creator.email(),
                r.disabledAt() == null ? null : r.disabledAt().toInstant());
    }
}

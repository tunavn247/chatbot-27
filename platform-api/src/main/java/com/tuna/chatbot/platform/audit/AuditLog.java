package com.tuna.chatbot.platform.audit;

import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * CF-45: nhật ký thao tác quản trị. Ghi trong <b>cùng transaction</b> với thay đổi ({@code MANDATORY}) ⇒ có bản ghi ⇔
 * thay đổi đã commit. Người thao tác + IP lấy từ request hiện tại (JWT {@code sub}/{@code email},
 * {@code getRemoteAddr()} — Caddy ghi đè {@code X-Forwarded-For}).
 *
 * <p><b>Không bao giờ</b> đưa secret, nội dung tài liệu, câu hỏi/câu trả lời hay system prompt vào {@code details}.
 */
@Service
public class AuditLog {

    /** Phần trước dấu chấm của {@code action} — bộ lọc {@code category} của API. */
    public static final Set<String> CATEGORIES = Set.of(
            "workspace",
            "auth",
            "member",
            "invitation",
            "provider",
            "knowledge_base",
            "document",
            "assistant",
            "api_key",
            "widget",
            "usage");

    public static final int DEFAULT_LIMIT = 50;
    public static final int MAX_LIMIT = 100;

    public record ActorView(UUID id, String email) {}

    public record AuditEvent(
            UUID id,
            Instant createdAt,
            ActorView actor,
            String action,
            String targetType,
            UUID targetId,
            String targetLabel,
            Map<String, Object> details,
            String ip) {}

    public record AuditPage(List<AuditEvent> items, String nextCursor) {}

    private static final TypeReference<LinkedHashMap<String, Object>> DETAILS = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;
    private final EntityManager entityManager;

    public AuditLog(JdbcClient jdbc, JsonMapper json, EntityManager entityManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.entityManager = entityManager;
    }

    /** Người thao tác = người dùng của JWT hiện tại (null nếu không có — vd. job hệ thống). */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(UUID workspaceId, String action, AuditTarget target, Map<String, ?> details) {
        record(currentActor(), workspaceId, action, target, details);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditActor actor, UUID workspaceId, String action, AuditTarget target, Map<String, ?> details) {
        String category = action.substring(0, Math.max(0, action.indexOf('.')));
        if (!CATEGORIES.contains(category)) {
            throw new IllegalArgumentException("Loại hành động audit lạ: " + action);
        }
        // Ghi bằng JDBC: đẩy thay đổi JPA đang chờ trước (vd. workspace vừa tạo lúc đăng ký — FK workspace_id).
        entityManager.flush();
        jdbc.sql("""
                        INSERT INTO audit_events (id, workspace_id, actor_user_id, actor_email, action,
                                                  target_type, target_id, target_label, details, ip)
                        VALUES (:id, :ws, :actor, :email, :action, :type, :targetId, :label,
                                CAST(:details AS jsonb), CAST(:ip AS inet))
                        """)
                .param("id", Ids.newId())
                .param("ws", workspaceId)
                .param("actor", actor == null ? null : actor.userId())
                .param("email", actor == null ? null : actor.email())
                .param("action", action)
                .param("type", target == null ? null : target.type())
                .param("targetId", target == null ? null : target.id())
                .param("label", target == null ? null : truncate(target.label()))
                .param("details", json.writeValueAsString(details == null ? Map.of() : details))
                .param("ip", clientIp())
                .update();
    }

    /** Mới nhất trước. {@code before} = id bản ghi cuối của trang trước (UUIDv7 tăng theo thời gian). */
    @Transactional(readOnly = true)
    public AuditPage list(UUID workspaceId, String category, UUID actorId, String before, Integer limit) {
        int size = limit == null ? DEFAULT_LIMIT : limit;
        if (size < 1 || size > MAX_LIMIT) {
            throw ApiException.badRequest("invalid_limit", "limit phải từ 1 đến " + MAX_LIMIT);
        }
        StringBuilder sql = new StringBuilder("""
                SELECT id, created_at, actor_user_id, actor_email, action, target_type, target_id, target_label,
                       details::text AS details, host(ip) AS ip
                FROM audit_events WHERE workspace_id = :ws""");
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ws", workspaceId);
        if (category != null && !category.isBlank()) {
            if (!CATEGORIES.contains(category.strip())) {
                throw ApiException.badRequest("invalid_category", "Loại hành động không hợp lệ");
            }
            sql.append(" AND action LIKE :prefix");
            params.put("prefix", category.strip() + ".%");
        }
        if (actorId != null) {
            sql.append(" AND actor_user_id = :actor");
            params.put("actor", actorId);
        }
        if (before != null && !before.isBlank()) {
            sql.append(" AND id < :before");
            params.put("before", cursor(before));
        }
        sql.append(" ORDER BY id DESC LIMIT :limit");
        params.put("limit", size + 1);
        List<AuditEvent> rows = new ArrayList<>(jdbc.sql(sql.toString())
                .params(params)
                .query((rs, i) -> {
                    UUID actor = rs.getObject("actor_user_id", UUID.class);
                    String email = rs.getString("actor_email");
                    return new AuditEvent(
                            rs.getObject("id", UUID.class),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            actor == null && email == null ? null : new ActorView(actor, email),
                            rs.getString("action"),
                            rs.getString("target_type"),
                            rs.getObject("target_id", UUID.class),
                            rs.getString("target_label"),
                            json.readValue(rs.getString("details"), DETAILS),
                            rs.getString("ip"));
                })
                .list());
        String next = null;
        if (rows.size() > size) {
            rows = new ArrayList<>(rows.subList(0, size));
            next = rows.getLast().id().toString();
        }
        return new AuditPage(List.copyOf(rows), next);
    }

    private static UUID cursor(String before) {
        try {
            return UUID.fromString(before.strip());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("invalid_cursor", "Con trỏ phân trang không hợp lệ");
        }
    }

    private static AuditActor currentActor() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            return new AuditActor(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("email"));
        }
        return null;
    }

    private static String clientIp() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            HttpServletRequest request = attributes.getRequest();
            String ip = request.getRemoteAddr();
            return ip == null || ip.isBlank() ? null : ip;
        }
        return null;
    }

    private static String truncate(String label) {
        return label == null || label.length() <= 300 ? label : label.substring(0, 300);
    }
}

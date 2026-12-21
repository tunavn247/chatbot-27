package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.audit.AuditRetention;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import tools.jackson.databind.JsonNode;

/**
 * CF-45: nhật ký thao tác quản trị — đúng hành động, người thao tác, IP; không có secret/nội dung; rollback không để lại
 * bản ghi; chỉ OWNER/ADMIN; phân trang con trỏ + lọc; job giữ hạn; mọi endpoint ghi đều được phân loại.
 */
class AuditLogIntegrationTest extends IntegrationTestSupport {

    private static final String API_KEY = "sk-audit-secret-9f8e7d6c5b4a";
    private static final String PROMPT = "BÍ-MẬT-PROMPT chỉ dùng nội bộ";
    private static final String DOC_TEXT = "NỘI-DUNG-MẬT của tài liệu";

    /**
     * Mọi endpoint ghi của {@code /api/v1}: hành động audit nó tạo, hoặc lý do được miễn. Endpoint mới chưa có ở đây ⇒
     * {@link #everyMutatingEndpointIsClassified()} đỏ.
     */
    private static final Map<String, String> CLASSIFIED = Map.ofEntries(
            Map.entry("POST /api/v1/auth/register", "workspace.created"),
            Map.entry("POST /api/v1/auth/login", "auth.login"),
            Map.entry("POST /api/v1/auth/switch-workspace", "auth.workspace_switched"),
            Map.entry("POST /api/v1/auth/change-password", "auth.password_changed"),
            Map.entry("POST /api/v1/auth/refresh", "miễn: chỉ xoay phiên"),
            Map.entry("POST /api/v1/auth/logout", "miễn: chỉ thu hồi phiên"),
            Map.entry("POST /api/v1/auth/password/forgot", "miễn: chưa xác thực, không gắn workspace"),
            Map.entry("POST /api/v1/auth/password/reset", "miễn: chưa xác thực, không gắn workspace"),
            Map.entry("PUT /api/v1/workspace/members/{id}", "member.role_changed"),
            Map.entry("DELETE /api/v1/workspace/members/{id}", "member.removed"),
            Map.entry("POST /api/v1/workspace/invitations", "invitation.created"),
            Map.entry("DELETE /api/v1/workspace/invitations/{id}", "invitation.revoked"),
            Map.entry("POST /api/v1/invitations/accept", "invitation.accepted"),
            Map.entry("POST /api/v1/invitations/preview", "miễn: chỉ đọc"),
            Map.entry("POST /api/v1/provider-connections", "provider.created"),
            Map.entry("PUT /api/v1/provider-connections/{id}", "provider.updated"),
            Map.entry("DELETE /api/v1/provider-connections/{id}", "provider.deleted"),
            Map.entry("POST /api/v1/provider-connections/{id}/test", "miễn: thử kết nối, không đổi dữ liệu"),
            Map.entry("POST /api/v1/knowledge-bases", "knowledge_base.created"),
            Map.entry("PUT /api/v1/knowledge-bases/{id}", "knowledge_base.updated"),
            Map.entry("DELETE /api/v1/knowledge-bases/{id}", "knowledge_base.deleted"),
            Map.entry("PUT /api/v1/knowledge-bases/{id}/embedding", "knowledge_base.embedding_changed"),
            Map.entry("POST /api/v1/knowledge-bases/{id}/embedding/retry", "knowledge_base.reembed_retried"),
            Map.entry("DELETE /api/v1/knowledge-bases/{id}/embedding/pending", "knowledge_base.reembed_cancelled"),
            Map.entry("POST /api/v1/knowledge-bases/reindex", "knowledge_base.reindexed_all"),
            Map.entry("POST /api/v1/knowledge-bases/{id}/reindex", "knowledge_base.reindexed"),
            Map.entry("POST /api/v1/knowledge-bases/{id}/documents", "document.uploaded"),
            Map.entry("PUT /api/v1/documents/{id}/metadata", "document.metadata_updated"),
            Map.entry("DELETE /api/v1/documents/{id}", "document.deleted"),
            Map.entry("POST /api/v1/documents/{id}/reindex", "document.reindexed"),
            Map.entry("POST /api/v1/assistants", "assistant.created"),
            Map.entry("PUT /api/v1/assistants/{id}", "assistant.updated"),
            Map.entry("DELETE /api/v1/assistants/{id}", "assistant.deleted"),
            Map.entry(
                    "POST /api/v1/assistants/{assistantId}/prompt-versions/{versionId}/restore",
                    "assistant.prompt_restored"),
            Map.entry("PUT /api/v1/assistants/{assistantId}/experiment", "assistant.experiment_started"),
            Map.entry("DELETE /api/v1/assistants/{assistantId}/experiment", "assistant.experiment_ended"),
            Map.entry("POST /api/v1/api-keys", "api_key.created"),
            Map.entry("DELETE /api/v1/api-keys/{id}", "api_key.revoked"),
            Map.entry("POST /api/v1/widgets", "widget.created"),
            Map.entry("PUT /api/v1/widgets/{id}", "widget.updated"),
            Map.entry("DELETE /api/v1/widgets/{id}", "widget.disabled"),
            Map.entry("PUT /api/v1/usage/prices", "usage.price_set"),
            Map.entry("DELETE /api/v1/usage/prices", "usage.price_deleted"),
            Map.entry("PUT /api/v1/usage/quota", "usage.quota_set"),
            Map.entry("POST /api/v1/chat/stream", "miễn: dữ liệu hội thoại của thành viên"),
            Map.entry("PATCH /api/v1/conversations/{id}", "miễn: dữ liệu hội thoại của thành viên"),
            Map.entry("DELETE /api/v1/conversations/{id}", "miễn: dữ liệu hội thoại của thành viên"),
            Map.entry("POST /api/v1/messages/{id}/feedback", "miễn: dữ liệu hội thoại của thành viên"));

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    AuditRetention retention;

    @Test
    void everyMutatingEndpointIsClassified() {
        Set<String> mutating = new TreeSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            for (String pattern : info.getPatternValues()) {
                if (!pattern.startsWith(API)) {
                    continue;
                }
                for (RequestMethod method : info.getMethodsCondition().getMethods()) {
                    if (method != RequestMethod.GET) {
                        mutating.add(method.name() + " " + pattern);
                    }
                }
            }
        }
        assertThat(mutating)
                .as("endpoint ghi mới phải được xếp vào CLASSIFIED (hành động audit hoặc lý do miễn)")
                .isSubsetOf(CLASSIFIED.keySet());
        assertThat(CLASSIFIED.keySet())
                .as("CLASSIFIED có endpoint không còn tồn tại")
                .isSubsetOf(mutating);
    }

    @Test
    void recordsAdminActionsWithActorAndIpButNoSecrets() throws Exception {
        String ownerEmail = "audit-owner-" + UUID.randomUUID() + "@example.com";
        Session owner = register(ownerEmail);
        JsonNode me = json.readTree(getOk(owner, "/api/v1/me"));
        UUID ws = UUID.fromString(me.get("workspace").get("id").asString());
        String ownerId = me.get("user").get("id").asString();

        // Đăng nhập từ IP cụ thể (Caddy đã ghi đè X-Forwarded-For ⇒ remoteAddr).
        mvc.perform(post("/api/v1/auth/login")
                        .with(r -> {
                            r.setRemoteAddr("203.0.113.7");
                            return r;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", ownerEmail, "password", "password-123"))))
                .andExpect(status().isOk());

        String provider = idOf(postJson(
                owner,
                "/api/v1/provider-connections",
                Map.of("name", "Mock", "preset", "mock", "type", "MOCK", "apiKey", API_KEY),
                201));
        putJson(
                owner,
                "/api/v1/provider-connections/" + provider,
                Map.of("name", "Mock 2", "preset", "mock", "type", "MOCK", "apiKey", API_KEY + "-new"));
        String kb = idOf(postJson(
                owner,
                "/api/v1/knowledge-bases",
                Map.of(
                        "name",
                        "Kho audit",
                        "embeddingConnectionId",
                        provider,
                        "embeddingModel",
                        "mock-embedding",
                        "embeddingDimensions",
                        256),
                201));
        putJson(owner, "/api/v1/knowledge-bases/" + kb, Map.of("name", "Kho audit 2"));
        String assistant = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Trợ lý", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        putJson(
                owner,
                "/api/v1/assistants/" + assistant,
                Map.of(
                        "name",
                        "Trợ lý",
                        "chatConnectionId",
                        provider,
                        "chatModel",
                        "mock-chat",
                        "systemPrompt",
                        PROMPT,
                        "temperature",
                        0.7));

        // Thao tác lỗi (kết nối không tồn tại ⇒ 404) không để lại bản ghi.
        long before = count(ws);
        postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Lỗi", "chatConnectionId", UUID.randomUUID().toString(), "chatModel", "x"),
                404);
        assertThat(count(ws)).isEqualTo(before);

        MvcResult uploaded = mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kb)
                        .file(new MockMultipartFile(
                                "file", "quy-che.txt", "text/plain", DOC_TEXT.getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isCreated())
                .andReturn();
        String document = idOf(uploaded.getResponse().getContentAsString(StandardCharsets.UTF_8));
        putJson(
                owner,
                "/api/v1/documents/" + document + "/metadata",
                Map.of("docType", "Quy chế", "tags", List.of("nhân sự")));
        deleteOk(owner, "/api/v1/documents/" + document);

        putJson(
                owner,
                "/api/v1/usage/prices",
                Map.of("model", "mock-chat", "inputPerMtok", 1.5, "outputPerMtok", 2, "currency", "USD"));
        mvc.perform(delete("/api/v1/usage/prices")
                        .param("model", "mock-chat")
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isNoContent());
        putJson(owner, "/api/v1/usage/quota", Map.of("monthlyTokenLimit", 5000));

        // Mời + chấp nhận: người thao tác là người được mời; MEMBER không đọc được nhật ký.
        String inviteeEmail = "audit-invitee-" + UUID.randomUUID() + "@example.com";
        JsonNode invitation = json.readTree(
                postJson(owner, "/api/v1/workspace/invitations", Map.of("email", inviteeEmail, "role", "MEMBER"), 201));
        String token = invitation.get("inviteUrl").asString().split("#token=")[1];
        Session invitee = register(inviteeEmail);
        String inviteeId = json.readTree(getOk(invitee, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString();
        postJson(invitee, "/api/v1/invitations/accept", Map.of("token", token), 200);
        Session asMember = switchTo(invitee, ws.toString());
        mvc.perform(get("/api/v1/audit-events").header("Authorization", "Bearer " + asMember.token()))
                .andExpect(status().isForbidden());
        putJson(owner, "/api/v1/workspace/members/" + inviteeId, Map.of("role", "ADMIN"));
        deleteOk(owner, "/api/v1/workspace/members/" + inviteeId);

        deleteOk(owner, "/api/v1/assistants/" + assistant);
        deleteOk(owner, "/api/v1/knowledge-bases/" + kb);
        deleteOk(owner, "/api/v1/provider-connections/" + provider);

        List<JsonNode> events = all(owner, null, null);
        List<String> actions = new ArrayList<>();
        events.reversed().forEach(e -> actions.add(e.get("action").asString()));
        assertThat(actions)
                .containsExactly(
                        "workspace.created",
                        "auth.login",
                        "provider.created",
                        "provider.updated",
                        "knowledge_base.created",
                        "knowledge_base.updated",
                        "assistant.created",
                        "assistant.updated",
                        "document.uploaded",
                        "document.metadata_updated",
                        "document.deleted",
                        "usage.price_set",
                        "usage.price_deleted",
                        "usage.quota_set",
                        "invitation.created",
                        "invitation.accepted",
                        "auth.workspace_switched",
                        "member.role_changed",
                        "member.removed",
                        "assistant.deleted",
                        "knowledge_base.deleted",
                        "provider.deleted");

        Map<String, JsonNode> byAction = new HashMap<>();
        events.forEach(e -> byAction.putIfAbsent(e.get("action").asString(), e));
        JsonNode login = byAction.get("auth.login");
        assertThat(login.get("actor").get("id").asString()).isEqualTo(ownerId);
        assertThat(login.get("actor").get("email").asString()).isEqualTo(ownerEmail);
        assertThat(login.get("ip").asString()).isEqualTo("203.0.113.7");
        assertThat(byAction.get("provider.created").get("ip").asString()).isEqualTo("127.0.0.1");

        JsonNode providerUpdated = byAction.get("provider.updated");
        assertThat(providerUpdated.get("targetLabel").asString()).isEqualTo("Mock 2");
        assertThat(providerUpdated.get("details").get("apiKeyChanged").asBoolean())
                .isTrue();
        assertThat(texts(providerUpdated.get("details").get("changed"))).containsExactly("name");
        assertThat(texts(byAction.get("assistant.updated").get("details").get("changed")))
                .containsExactlyInAnyOrder("systemPrompt", "temperature");
        assertThat(byAction.get("document.uploaded").get("targetLabel").asString())
                .isEqualTo("quy-che.txt");
        assertThat(byAction.get("member.role_changed")
                        .get("details")
                        .get("from")
                        .asString())
                .isEqualTo("MEMBER");
        assertThat(byAction.get("member.role_changed").get("details").get("to").asString())
                .isEqualTo("ADMIN");
        assertThat(byAction.get("member.removed").get("targetLabel").asString()).isEqualTo(inviteeEmail);
        assertThat(byAction.get("usage.quota_set").get("details").get("to").asLong())
                .isEqualTo(5000);
        JsonNode accepted = byAction.get("invitation.accepted");
        assertThat(accepted.get("actor").get("email").asString()).isEqualTo(inviteeEmail);

        // Không secret/nội dung ở cả API lẫn DB.
        String raw = String.join(
                "\n",
                jdbc.queryForList(
                        "SELECT coalesce(details::text, '') || coalesce(target_label, '') FROM audit_events"
                                + " WHERE workspace_id = ?",
                        String.class,
                        ws));
        assertThat(raw).doesNotContain(API_KEY, "BÍ-MẬT", "NỘI-DUNG-MẬT");
        assertThat(getOk(owner, "/api/v1/audit-events?limit=100")).doesNotContain(API_KEY, "BÍ-MẬT", "NỘI-DUNG-MẬT");

        // Phân trang con trỏ = toàn bộ danh sách; lọc theo loại và người thao tác.
        List<String> paged = new ArrayList<>();
        String cursor = null;
        do {
            JsonNode page = json.readTree(
                    getOk(owner, "/api/v1/audit-events?limit=5" + (cursor == null ? "" : "&before=" + cursor)));
            page.get("items").forEach(e -> paged.add(e.get("id").asString()));
            cursor = page.get("nextCursor").isNull()
                    ? null
                    : page.get("nextCursor").asString();
        } while (cursor != null);
        assertThat(paged)
                .isEqualTo(events.stream().map(e -> e.get("id").asString()).toList());
        assertThat(all(owner, "provider", null))
                .extracting(e -> e.get("action").asString())
                .containsExactly("provider.deleted", "provider.updated", "provider.created");
        assertThat(all(owner, null, inviteeId))
                .extracting(e -> e.get("action").asString())
                .containsExactly("auth.workspace_switched", "invitation.accepted");

        for (String bad : List.of("category=chat", "limit=0", "limit=101", "before=abc")) {
            mvc.perform(get("/api/v1/audit-events?" + bad).header("Authorization", "Bearer " + owner.token()))
                    .andExpect(status().isBadRequest());
        }

        // Không có endpoint sửa/xoá nhật ký.
        mvc.perform(delete("/api/v1/audit-events").header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().is(405));

        // Job giữ hạn: bản ghi cũ hơn 365 ngày bị xoá, bản ghi mới giữ nguyên.
        long kept = count(ws);
        jdbc.update(
                "INSERT INTO audit_events (id, workspace_id, action, created_at) VALUES (?, ?, 'auth.login',"
                        + " now() - interval '400 days')",
                UUID.randomUUID(),
                ws);
        assertThat(count(ws)).isEqualTo(kept + 1);
        assertThat(retention.purgeExpired()).isGreaterThanOrEqualTo(1);
        assertThat(count(ws)).isEqualTo(kept);
    }

    @Test
    void listIsScopedToTheCallersWorkspace() throws Exception {
        Session a = register("audit-a-" + UUID.randomUUID() + "@example.com");
        Session b = register("audit-b-" + UUID.randomUUID() + "@example.com");
        postJson(a, "/api/v1/provider-connections", Map.of("name", "Chỉ của A", "preset", "mock", "type", "MOCK"), 201);
        assertThat(getOk(b, "/api/v1/audit-events")).doesNotContain("Chỉ của A");
        assertThat(all(b, null, null))
                .extracting(e -> e.get("action").asString())
                .containsExactly("workspace.created");
    }

    // ---------------------------------------------------------------------------------------------------------------

    private List<JsonNode> all(Session session, String category, String actorId) throws Exception {
        StringBuilder url = new StringBuilder("/api/v1/audit-events?limit=100");
        if (category != null) {
            url.append("&category=").append(category);
        }
        if (actorId != null) {
            url.append("&actorId=").append(actorId);
        }
        JsonNode page = json.readTree(getOk(session, url.toString()));
        assertThat(page.get("nextCursor").isNull()).isTrue();
        List<JsonNode> items = new ArrayList<>();
        page.get("items").forEach(items::add);
        return items;
    }

    private Session switchTo(Session s, String workspaceId) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/switch-workspace")
                        .header("Authorization", "Bearer " + s.token())
                        .cookie(s.refresh())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", workspaceId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspace.id").value(workspaceId))
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    private void putJson(Session s, String url, Object body) throws Exception {
        mvc.perform(put(url).header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().is2xxSuccessful());
    }

    private void deleteOk(Session s, String url) throws Exception {
        mvc.perform(delete(url).header("Authorization", "Bearer " + s.token())).andExpect(status().isNoContent());
    }

    private long count(UUID workspaceId) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM audit_events WHERE workspace_id = ?", Long.class, workspaceId);
        return n == null ? 0 : n;
    }

    private static List<String> texts(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(v -> values.add(v.asString()));
        return values;
    }
}

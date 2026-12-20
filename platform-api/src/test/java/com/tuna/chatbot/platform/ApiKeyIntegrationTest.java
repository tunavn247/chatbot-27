package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceRole;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceMemberRepository;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * CF-60: khoá API cho tích hợp. Bí mật chỉ trả một lần và không nằm trong DB; khoá chỉ chat được với trợ lý của nó qua
 * {@code /api/public/v1}; hội thoại của khoá tách khỏi người dùng và khoá khác; tính vào usage và hạn mức token.
 */
class ApiKeyIntegrationTest extends IntegrationTestSupport {

    private static final Pattern KEY_FORMAT = Pattern.compile("^tcb_[a-z0-9]{12}_[A-Za-z0-9_-]{43}$");
    private static final Pattern CONVERSATION_ID = Pattern.compile("\"conversationId\":\"([0-9a-f-]{36})\"");

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JwtTokenService tokens;

    @Autowired
    WorkspaceMemberRepository members;

    record Workspace(Session owner, UUID id, String assistant, String otherAssistant) {}

    record Created(String id, String secret) {}

    @BeforeEach
    void engineAnswers() {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent("token", "{\"delta\":\"Chào\"}"));
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Chào\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":40,\"outputTokens\":2},"
                                    + "\"latencyMs\":5}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
    }

    @Test
    void keyChatsWithItsAssistantOnlyAndIsRevocable() throws Exception {
        Workspace ws = workspace("apikey");
        Created key = create(ws.owner(), "Website bán hàng", ws.assistant());
        assertThat(key.secret()).matches(KEY_FORMAT);

        // Bí mật không nằm trong DB, danh sách, hay nhật ký.
        String rows = jdbc.queryForList("SELECT * FROM api_keys WHERE workspace_id = ?", ws.id())
                .toString();
        assertThat(rows)
                .doesNotContain(key.secret())
                .doesNotContain(key.secret().substring(17));
        String listed = getOk(ws.owner(), "/api/v1/api-keys");
        assertThat(listed).doesNotContain(key.secret().substring(17)).contains("Website bán hàng");
        JsonNode view = json.readTree(listed).get(0);
        assertThat(view.get("assistantName").asString()).isEqualTo("Trợ lý");
        assertThat(view.get("prefix").asString()).isEqualTo(key.secret().substring(4, 16));
        assertThat(view.get("createdBy").asString()).startsWith("apikey-");
        assertThat(view.get("lastUsedAt").isNull()).isTrue();
        assertThat(view.get("revokedAt").isNull()).isTrue();

        // Thông tin trợ lý + chat + hỏi tiếp.
        mvc.perform(get("/api/public/v1/assistant").header("Authorization", "Bearer " + key.secret()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ws.assistant()))
                .andExpect(jsonPath("$.name").value("Trợ lý"));
        MockHttpServletResponse first = publicChat(key.secret(), null);
        assertThat(first.getStatus()).isEqualTo(200);
        String body = first.getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).contains("event:conversation").contains("event:done").contains("Chào");
        String conversation = conversationId(body);
        assertThat(publicChat(key.secret(), conversation).getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM messages WHERE conversation_id = ?::uuid", Long.class, conversation))
                .isEqualTo(4);
        Map<String, Object> owner =
                jdbc.queryForMap("SELECT user_id, api_key_id FROM conversations WHERE id = ?::uuid", conversation);
        assertThat(owner.get("user_id")).isNull();
        assertThat(owner.get("api_key_id")).hasToString(key.id());
        assertThat(json.readTree(getOk(ws.owner(), "/api/v1/api-keys"))
                        .get(0)
                        .get("lastUsedAt")
                        .isNull())
                .isFalse();

        // Hội thoại của khoá không lộ cho người dùng; hội thoại người dùng / khoá khác không mở được bằng khoá.
        assertThat(getOk(ws.owner(), "/api/v1/conversations")).doesNotContain(conversation);
        mvc.perform(get("/api/v1/conversations/" + conversation + "/messages")
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isNotFound());
        String userConversation = conversationId(userChat(ws.owner(), ws.assistant()));
        assertThat(publicChat(key.secret(), userConversation).getStatus()).isEqualTo(404);
        Created sibling = create(ws.owner(), "Bot nội bộ", ws.assistant());
        assertThat(publicChat(sibling.secret(), conversation).getStatus()).isEqualTo(404);
        // Khoá của trợ lý khác không mở được hội thoại của trợ lý này.
        Created other = create(ws.owner(), "Trợ lý khác", ws.otherAssistant());
        assertThat(publicChat(other.secret(), conversation).getStatus()).isEqualTo(404);

        // Usage: hội thoại qua khoá có nhãn riêng ở breakdown theo người dùng.
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        JsonNode byUser = json.readTree(
                        getOk(ws.owner(), "/api/v1/usage/breakdown?by=user&from=" + today + "&to=" + today))
                .get("items");
        assertThat(byUser.toString()).contains("API · Website bán hàng").contains("Tester");

        // Khoá chỉ dùng được ở /api/public; JWT không dùng được ở /api/public.
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + key.secret()))
                .andExpect(status().isUnauthorized());
        for (String header : new String[] {
            "Bearer " + ws.owner().token(), "Bearer tcb_nope", "Basic abc", "Bearer " + key.secret() + "x"
        }) {
            mvc.perform(get("/api/public/v1/assistant").header("Authorization", header))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("invalid_api_key"));
        }
        mvc.perform(get("/api/public/v1/assistant"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("invalid_api_key"));
        // Khoá đúng prefix nhưng sai bí mật.
        String forged = key.secret().substring(0, 17) + "A".repeat(43);
        mvc.perform(get("/api/public/v1/assistant").header("Authorization", "Bearer " + forged))
                .andExpect(status().isUnauthorized());

        // Hạn mức token áp cho cả chat qua khoá.
        putQuota(ws.owner(), 1L);
        MockHttpServletResponse limited = publicChat(key.secret(), null);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getContentAsString(StandardCharsets.UTF_8)).contains("token_quota_exceeded");
        putQuota(ws.owner(), null);

        // Thu hồi: idempotent, khoá hết dùng được, khoá khác không ảnh hưởng.
        revoke(ws.owner(), key.id());
        revoke(ws.owner(), key.id());
        assertThat(publicChat(key.secret(), null).getStatus()).isEqualTo(401);
        assertThat(publicChat(sibling.secret(), null).getStatus()).isEqualTo(200);
        JsonNode afterRevoke = json.readTree(getOk(ws.owner(), "/api/v1/api-keys"));
        assertThat(afterRevoke.get(afterRevoke.size() - 1).get("id").asString())
                .as("khoá đã thu hồi xếp cuối")
                .isEqualTo(key.id());
        assertThat(afterRevoke.get(afterRevoke.size() - 1).get("revokedAt").isNull())
                .isFalse();

        // Nhật ký: tạo ×3, thu hồi ×1 (lần thu hồi thứ hai không ghi), không chứa bí mật.
        String audit = getOk(ws.owner(), "/api/v1/audit-events?category=api_key");
        assertThat(json.readTree(audit).get("items")).hasSize(4);
        assertThat(audit)
                .contains("api_key.revoked")
                .doesNotContain(key.secret().substring(17));
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM audit_events WHERE workspace_id = ? AND details::text LIKE ?",
                        Long.class,
                        ws.id(),
                        "%" + key.secret().substring(17) + "%"))
                .isZero();
    }

    @Test
    void managementIsAdminOnlyValidatedAndScoped() throws Exception {
        Workspace ws = workspace("apikey-admin");
        Workspace intruder = workspace("apikey-intruder");

        // Trợ lý của workspace khác ⇒ 404; tên rỗng / quá dài ⇒ 400.
        mvc.perform(post("/api/v1/api-keys")
                        .header("Authorization", "Bearer " + intruder.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "x", "assistantId", ws.assistant()))))
                .andExpect(status().isNotFound());
        for (String name : new String[] {" ", "x".repeat(101)}) {
            mvc.perform(post("/api/v1/api-keys")
                            .header("Authorization", "Bearer " + ws.owner().token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("name", name, "assistantId", ws.assistant()))))
                    .andExpect(status().isBadRequest());
        }

        Session member = member(ws);
        mvc.perform(get("/api/v1/api-keys").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/api-keys")
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "x", "assistantId", ws.assistant()))))
                .andExpect(status().isForbidden());

        // Giới hạn số khoá đang hoạt động; thu hồi bớt thì tạo lại được.
        Created first = create(ws.owner(), "k0", ws.assistant());
        for (int i = 1; i < 50; i++) {
            create(ws.owner(), "k" + i, ws.assistant());
        }
        mvc.perform(post("/api/v1/api-keys")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("name", "k50", "assistantId", ws.assistant()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("api_key_limit_reached"));
        revoke(ws.owner(), first.id());
        Created replacement = create(ws.owner(), "k50", ws.assistant());

        // Workspace khác không thấy / thu hồi được khoá.
        assertThat(getOk(intruder.owner(), "/api/v1/api-keys")).doesNotContain(replacement.id());
        mvc.perform(delete("/api/v1/api-keys/" + replacement.id())
                        .header("Authorization", "Bearer " + intruder.owner().token()))
                .andExpect(status().isNotFound());
        assertThat(publicChat(replacement.secret(), null).getStatus()).isEqualTo(200);

        // Xoá trợ lý ⇒ khoá (và hội thoại của khoá) bị xoá theo.
        mvc.perform(delete("/api/v1/assistants/" + ws.assistant())
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isNoContent());
        assertThat(publicChat(replacement.secret(), null).getStatus()).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM api_keys WHERE workspace_id = ?", Long.class, ws.id()))
                .isZero();
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM conversations WHERE workspace_id = ? AND api_key_id IS NOT NULL",
                        Long.class,
                        ws.id()))
                .isZero();
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Workspace workspace(String prefix) throws Exception {
        Session owner = register(prefix + "-" + UUID.randomUUID() + "@example.com");
        UUID id = UUID.fromString(json.readTree(getOk(owner, "/api/v1/me"))
                .get("workspace")
                .get("id")
                .asString());
        String provider = idOf(postJson(
                owner, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
        String assistant = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Trợ lý", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        String other = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Trợ lý 2", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        return new Workspace(owner, id, assistant, other);
    }

    private Session member(Workspace ws) throws Exception {
        String email = "apikey-member-" + UUID.randomUUID() + "@example.com";
        Session personal = register(email);
        UUID userId = UUID.fromString(json.readTree(getOk(personal, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString());
        members.save(new WorkspaceMember(ws.id(), userId, WorkspaceRole.MEMBER));
        return new Session(tokens.issue(userId, ws.id(), "MEMBER", email).value(), null);
    }

    private Created create(Session owner, String name, String assistant) throws Exception {
        JsonNode created =
                json.readTree(postJson(owner, "/api/v1/api-keys", Map.of("name", name, "assistantId", assistant), 201));
        return new Created(
                created.get("apiKey").get("id").asString(),
                created.get("secret").asString());
    }

    private void revoke(Session owner, String id) throws Exception {
        mvc.perform(delete("/api/v1/api-keys/" + id).header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isNoContent());
    }

    private void putQuota(Session owner, Long limit) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("monthlyTokenLimit", limit);
        mvc.perform(put("/api/v1/usage/quota")
                        .header("Authorization", "Bearer " + owner.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    private MockHttpServletResponse publicChat(String key, String conversationId) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("message", "Xin chào");
        if (conversationId != null) {
            body.put("conversationId", conversationId);
        }
        MvcResult started = mvc.perform(post("/api/public/v1/chat")
                        .header("Authorization", "Bearer " + key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_PROBLEM_JSON)
                        .content(json.writeValueAsString(body)))
                .andReturn();
        if (!started.getRequest().isAsyncStarted()) {
            return started.getResponse();
        }
        started.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(started)).andReturn().getResponse();
    }

    private String userChat(Session session, String assistant) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Xin chào"))))
                .andReturn();
        started.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private static String conversationId(String sse) {
        Matcher matcher = CONVERSATION_ID.matcher(sse);
        assertThat(matcher.find()).as("SSE có conversationId: " + sse).isTrue();
        return matcher.group(1);
    }
}

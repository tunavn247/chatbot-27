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
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * CF-16: hạn mức token theo workspace / tháng UTC. Engine mock trả 40 token vào + 2 token ra mỗi lượt; bộ đếm cộng
 * trong transaction lưu câu trả lời, không giảm khi xoá hội thoại; hạn mức chặn lượt mới (mọi vai trò) trước khi ghi gì.
 */
class TokenQuotaIntegrationTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JwtTokenService tokens;

    @Autowired
    WorkspaceMemberRepository members;

    record Workspace(Session owner, UUID id, String assistant) {}

    @BeforeEach
    void engineAnswers() {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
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
    void countsRepliesAndBlocksNewChatsOnceTheMonthlyLimitIsReached() throws Exception {
        Workspace ws = workspace("quota");
        JsonNode empty = quota(ws.owner());
        assertThat(empty.get("period").asString())
                .isEqualTo(YearMonth.now(ZoneOffset.UTC).toString());
        assertThat(Instant.parse(empty.get("resetsAt").asString())).isAfter(Instant.now());
        assertThat(empty.get("monthlyTokenLimit").isNull()).isTrue();
        assertThat(empty.get("remainingTokens").isNull()).isTrue();
        assertThat(empty.get("usedTokens").asLong()).isZero();
        assertThat(empty.get("exceeded").asBoolean()).isFalse();

        assertThat(chat(ws.owner(), ws.assistant()).getStatus()).isEqualTo(200);
        assertThat(chat(ws.owner(), ws.assistant()).getStatus()).isEqualTo(200);
        JsonNode used = quota(ws.owner());
        assertThat(used.get("assistantMessages").asLong()).isEqualTo(2);
        assertThat(used.get("inputTokens").asLong()).isEqualTo(80);
        assertThat(used.get("outputTokens").asLong()).isEqualTo(4);
        assertThat(used.get("usedTokens").asLong()).isEqualTo(84);

        // Xoá hội thoại không "hoàn" hạn mức.
        for (UUID conversation :
                jdbc.queryForList("SELECT id FROM conversations WHERE workspace_id = ?", UUID.class, ws.id())) {
            mvc.perform(delete("/api/v1/conversations/" + conversation)
                            .header("Authorization", "Bearer " + ws.owner().token()))
                    .andExpect(status().isNoContent());
        }
        assertThat(count("messages", ws.id())).isZero();
        assertThat(quota(ws.owner()).get("usedTokens").asLong()).isEqualTo(84);

        JsonNode limited = putQuota(ws.owner(), 100L, 200);
        assertThat(limited.get("monthlyTokenLimit").asLong()).isEqualTo(100);
        assertThat(limited.get("remainingTokens").asLong()).isEqualTo(16);
        assertThat(limited.get("exceeded").asBoolean()).isFalse();

        // Hạn mức mềm: còn 16 token vẫn được hỏi; lượt này vượt (126 ≥ 100) ⇒ lượt sau bị chặn.
        assertThat(chat(ws.owner(), ws.assistant()).getStatus()).isEqualTo(200);
        JsonNode over = quota(ws.owner());
        assertThat(over.get("usedTokens").asLong()).isEqualTo(126);
        assertThat(over.get("remainingTokens").asLong()).isZero();
        assertThat(over.get("exceeded").asBoolean()).isTrue();

        long conversations = count("conversations", ws.id());
        long messages = count("messages", ws.id());
        MockHttpServletResponse rejected = chat(ws.owner(), ws.assistant());
        assertThat(rejected.getStatus()).isEqualTo(429);
        JsonNode problem = json.readTree(rejected.getContentAsString(StandardCharsets.UTF_8));
        assertThat(problem.get("code").asString()).isEqualTo("token_quota_exceeded");
        assertThat(problem.get("detail").asString()).contains("100 token");

        // MEMBER cũng bị chặn; không câu hỏi/hội thoại nào được lưu.
        Session member = member(ws);
        assertThat(chat(member, ws.assistant()).getStatus()).isEqualTo(429);
        assertThat(count("conversations", ws.id())).isEqualTo(conversations);
        assertThat(count("messages", ws.id())).isEqualTo(messages);

        // Workspace khác không bị ảnh hưởng.
        Workspace other = workspace("quota-other");
        assertThat(chat(other.owner(), other.assistant()).getStatus()).isEqualTo(200);
        assertThat(quota(other.owner()).get("usedTokens").asLong()).isEqualTo(42);
        assertThat(quota(ws.owner()).get("usedTokens").asLong()).isEqualTo(126);

        // Nâng hoặc bỏ hạn mức ⇒ chat lại được.
        assertThat(putQuota(ws.owner(), 1_000L, 200).get("exceeded").asBoolean())
                .isFalse();
        assertThat(chat(member, ws.assistant()).getStatus()).isEqualTo(200);
        putQuota(ws.owner(), 168L, 200);
        assertThat(chat(ws.owner(), ws.assistant()).getStatus()).isEqualTo(429);
        JsonNode cleared = putQuota(ws.owner(), null, 200);
        assertThat(cleared.get("monthlyTokenLimit").isNull()).isTrue();
        assertThat(cleared.get("exceeded").asBoolean()).isFalse();
        assertThat(chat(ws.owner(), ws.assistant()).getStatus()).isEqualTo(200);
        assertThat(quota(ws.owner()).get("usedTokens").asLong()).isEqualTo(210);
    }

    @Test
    void validatesTheLimitAndIsAdminOnly() throws Exception {
        Workspace ws = workspace("quota-validate");
        for (long invalid : new long[] {0, -5, 1_000_000_000_001L}) {
            mvc.perform(put("/api/v1/usage/quota")
                            .header("Authorization", "Bearer " + ws.owner().token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"monthlyTokenLimit\":" + invalid + "}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("validation_failed"));
        }
        assertThat(putQuota(ws.owner(), 1_000_000_000_000L, 200)
                        .get("monthlyTokenLimit")
                        .asLong())
                .isEqualTo(1_000_000_000_000L);

        Session member = member(ws);
        mvc.perform(get("/api/v1/usage/quota").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/usage/quota")
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"monthlyTokenLimit\":null}"))
                .andExpect(status().isForbidden());
        assertThat(quota(ws.owner()).get("monthlyTokenLimit").asLong()).isEqualTo(1_000_000_000_000L);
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
        return new Workspace(owner, id, assistant);
    }

    private Session member(Workspace ws) throws Exception {
        String email = "quota-member-" + UUID.randomUUID() + "@example.com";
        Session personal = register(email);
        UUID userId = UUID.fromString(json.readTree(getOk(personal, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString());
        members.save(new WorkspaceMember(ws.id(), userId, WorkspaceRole.MEMBER));
        return new Session(tokens.issue(userId, ws.id(), "MEMBER", email).value(), null);
    }

    private MockHttpServletResponse chat(Session session, String assistant) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM, MediaType.APPLICATION_PROBLEM_JSON)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Xin chào"))))
                .andReturn();
        if (!started.getRequest().isAsyncStarted()) {
            return started.getResponse();
        }
        started.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(started)).andReturn().getResponse();
    }

    private JsonNode quota(Session session) throws Exception {
        return json.readTree(getOk(session, "/api/v1/usage/quota"));
    }

    private JsonNode putQuota(Session session, Long limit, int expected) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("monthlyTokenLimit", limit);
        return json.readTree(mvc.perform(put("/api/v1/usage/quota")
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private long count(String table, UUID workspaceId) {
        Long n = jdbc.queryForObject(
                "SELECT count(*) FROM " + table + " WHERE workspace_id = ?", Long.class, workspaceId);
        return n == null ? 0 : n;
    }
}

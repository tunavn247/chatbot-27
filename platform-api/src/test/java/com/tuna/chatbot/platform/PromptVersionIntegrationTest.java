package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * CF-37: phiên bản system prompt + thử nghiệm A/B. Engine mock ghi lại prompt nhận được theo câu hỏi (câu hỏi duy nhất
 * mỗi lượt) để đối chiếu với phiên bản đã gắn cho hội thoại.
 */
class PromptVersionIntegrationTest extends IntegrationTestSupport {

    private static final Pattern CONVERSATION_ID = Pattern.compile("\"conversationId\":\"([0-9a-f-]{36})\"");
    private static final Pattern MESSAGE_ID = Pattern.compile("\"messageId\":\"([0-9a-f-]{36})\"");

    @Autowired
    JdbcTemplate jdbc;

    /** câu hỏi → system prompt engine nhận. */
    private final Map<String, String> promptByQuery = new ConcurrentHashMap<>();

    record Assistant(Session owner, String id, String provider) {}

    record Turn(String conversationId, String messageId, String prompt) {}

    @BeforeEach
    void engineRecordsPrompts() {
        doAnswer(inv -> {
                    ChatRequest request = inv.getArgument(0);
                    promptByQuery.put(request.query(), request.assistant().systemPrompt());
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"ok\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":10,\"outputTokens\":3},"
                                    + "\"latencyMs\":5}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
    }

    @Test
    void versionsAreRecordedOnlyWhenThePromptChangesAndCanBeRestored() throws Exception {
        Assistant a = assistant("Bạn là trợ lý A.");
        JsonNode v1 = history(a);
        assertThat(v1.get("versions")).hasSize(1);
        assertThat(v1.get("versions").get(0).get("version").asInt()).isEqualTo(1);
        assertThat(v1.get("versions").get(0).get("current").asBoolean()).isTrue();
        assertThat(v1.get("experiment").isNull()).isTrue();
        String version1 = v1.get("currentVersionId").asString();

        // Đổi tên, giữ prompt ⇒ không có phiên bản mới; đổi prompt ⇒ phiên bản 2.
        update(a, "Trợ lý mới tên", "Bạn là trợ lý A.");
        assertThat(history(a).get("versions")).hasSize(1);
        update(a, "Trợ lý mới tên", "Bạn là trợ lý B.");
        JsonNode v2 = history(a);
        assertThat(v2.get("versions")).hasSize(2);
        assertThat(v2.get("versions").get(0).get("version").asInt()).isEqualTo(2);
        assertThat(v2.get("versions").get(0).get("systemPrompt").asString()).isEqualTo("Bạn là trợ lý B.");
        assertThat(v2.get("versions").get(0).get("createdBy").asString()).isNotBlank();
        String version2 = v2.get("currentVersionId").asString();
        assertThat(version2).isNotEqualTo(version1);
        assertThat(chat(a, null, "q-v2").prompt()).isEqualTo("Bạn là trợ lý B.");

        // Khôi phục phiên bản 1: không tạo phiên bản mới, form sửa + chat dùng lại prompt cũ.
        JsonNode restored = json.readTree(postJson(
                a.owner(),
                "/api/v1/assistants/" + a.id() + "/prompt-versions/" + version1 + "/restore",
                Map.of(),
                200));
        assertThat(restored.get("currentVersionId").asString()).isEqualTo(version1);
        assertThat(restored.get("versions")).hasSize(2);
        assertThat(json.readTree(getOk(a.owner(), "/api/v1/assistants/" + a.id()))
                        .get("systemPrompt")
                        .asString())
                .isEqualTo("Bạn là trợ lý A.");
        assertThat(chat(a, null, "q-restored").prompt()).isEqualTo("Bạn là trợ lý A.");
        assertThat(getOk(a.owner(), "/api/v1/audit-events?category=assistant")).contains("assistant.prompt_restored");

        // Phiên bản của trợ lý khác ⇒ 404.
        Assistant other = assistant("Khác");
        mvc.perform(post("/api/v1/assistants/" + a.id() + "/prompt-versions/"
                                + history(other).get("currentVersionId").asString() + "/restore")
                        .header("Authorization", "Bearer " + a.owner().token()))
                .andExpect(status().isNotFound());
    }

    @Test
    void abTestSplitsNewConversationsKeepsThemStickyAndReportsStats() throws Exception {
        Assistant a = assistant("Prompt A");
        update(a, "Trợ lý", "Prompt B");
        JsonNode versions = history(a);
        String versionB = versions.get("currentVersionId").asString();
        String versionA = versions.get("versions").get(1).get("id").asString();
        postJson(
                a.owner(), "/api/v1/assistants/" + a.id() + "/prompt-versions/" + versionA + "/restore", Map.of(), 200);

        // Không hợp lệ: B trùng A, tỉ lệ ngoài 1–99.
        assertThat(experiment(a, versionA, 50, 400).get("code").asString()).isEqualTo("experiment_same_version");
        for (int percent : new int[] {0, 100}) {
            mvc.perform(put("/api/v1/assistants/" + a.id() + "/experiment")
                            .header("Authorization", "Bearer " + a.owner().token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(Map.of("versionId", versionB, "percent", percent))))
                    .andExpect(status().isBadRequest());
        }
        JsonNode started = experiment(a, versionB, 99, 200);
        assertThat(started.get("experiment").get("versionId").asString()).isEqualTo(versionB);
        assertThat(started.get("experiment").get("version").asInt()).isEqualTo(2);
        assertThat(started.get("experiment").get("percent").asInt()).isEqualTo(99);

        // 99%: hội thoại mới gần như luôn B; prompt engine nhận khớp phiên bản đã gắn.
        Turn bTurn = null;
        for (int i = 0; i < 20 && bTurn == null; i++) {
            Turn turn = chat(a, null, "q-new-" + i);
            String pinned = pinned(turn.conversationId());
            assertThat(turn.prompt()).isEqualTo(pinned.equals(versionB) ? "Prompt B" : "Prompt A");
            if (pinned.equals(versionB)) {
                bTurn = turn;
            }
        }
        assertThat(bTurn).as("99% hội thoại mới nhận B").isNotNull();

        // Hạ tỉ lệ xuống 1%: hội thoại đã nhận B vẫn hỏi tiếp bằng B.
        experiment(a, versionB, 1, 200);
        Turn followUp = chat(a, bTurn.conversationId(), "q-follow-b");
        assertThat(followUp.prompt()).isEqualTo("Prompt B");
        Turn aTurn = null;
        for (int i = 0; i < 20 && aTurn == null; i++) {
            Turn turn = chat(a, null, "q-low-" + i);
            if (pinned(turn.conversationId()).equals(versionA)) {
                aTurn = turn;
            }
        }
        assertThat(aTurn).as("1% ⇒ hội thoại mới gần như luôn A").isNotNull();
        assertThat(aTurn.prompt()).isEqualTo("Prompt A");

        // Đang thử nghiệm: không đổi / khôi phục prompt được.
        mvc.perform(put("/api/v1/assistants/" + a.id())
                        .header("Authorization", "Bearer " + a.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(assistantBody("Trợ lý", "Prompt C", a.provider()))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("experiment_running"));
        mvc.perform(post("/api/v1/assistants/" + a.id() + "/prompt-versions/" + versionB + "/restore")
                        .header("Authorization", "Bearer " + a.owner().token()))
                .andExpect(status().isConflict());
        // …nhưng đổi trường khác vẫn được.
        update(a, "Tên mới khi thử nghiệm", "Prompt A");

        // Đánh giá + thống kê theo phiên bản.
        postJson(a.owner(), "/api/v1/messages/" + followUp.messageId() + "/feedback", Map.of("rating", "UP"), 204);
        postJson(a.owner(), "/api/v1/messages/" + aTurn.messageId() + "/feedback", Map.of("rating", "DOWN"), 204);
        JsonNode stats = json.readTree(getOk(a.owner(), "/api/v1/assistants/" + a.id() + "/prompt-versions/stats"));
        assertThat(stats).hasSize(2);
        JsonNode b = byVersion(stats, versionB);
        JsonNode aStats = byVersion(stats, versionA);
        assertThat(b.get("experiment").asBoolean()).isTrue();
        assertThat(aStats.get("current").asBoolean()).isTrue();
        assertThat(b.get("thumbsUp").asLong()).isEqualTo(1);
        assertThat(aStats.get("thumbsDown").asLong()).isEqualTo(1);
        long replies = jdbc.queryForObject(
                "SELECT count(*) FROM messages m JOIN conversations c ON c.id = m.conversation_id"
                        + " WHERE c.assistant_id = ?::uuid AND m.role = 'ASSISTANT'",
                Long.class,
                a.id());
        assertThat(b.get("replies").asLong() + aStats.get("replies").asLong()).isEqualTo(replies);
        assertThat(b.get("outputTokens").asLong())
                .isEqualTo(3 * b.get("replies").asLong());

        // Kết thúc, chọn B: B thành phiên bản đang dùng; hội thoại A cũ chuyển sang B (prompt hiện hành).
        JsonNode ended = json.readTree(mvc.perform(delete("/api/v1/assistants/" + a.id() + "/experiment?adopt=true")
                        .header("Authorization", "Bearer " + a.owner().token()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(ended.get("currentVersionId").asString()).isEqualTo(versionB);
        assertThat(ended.get("experiment").isNull()).isTrue();
        assertThat(chat(a, aTurn.conversationId(), "q-after-adopt").prompt()).isEqualTo("Prompt B");
        assertThat(json.readTree(getOk(a.owner(), "/api/v1/assistants/" + a.id()))
                        .get("systemPrompt")
                        .asString())
                .isEqualTo("Prompt B");
        mvc.perform(delete("/api/v1/assistants/" + a.id() + "/experiment")
                        .header("Authorization", "Bearer " + a.owner().token()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("no_experiment"));

        // Giữ A: thử lại với A = B hiện tại, B = phiên bản 1; kết thúc mặc định ⇒ giữ nguyên.
        experiment(a, versionA, 50, 200);
        mvc.perform(delete("/api/v1/assistants/" + a.id() + "/experiment")
                        .header("Authorization", "Bearer " + a.owner().token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersionId").value(versionB));
        String audit = getOk(a.owner(), "/api/v1/audit-events?category=assistant");
        assertThat(audit).contains("assistant.experiment_started").contains("assistant.experiment_ended");
        assertThat(audit).doesNotContain("Prompt A").doesNotContain("Prompt B");
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Assistant assistant(String prompt) throws Exception {
        Session owner = register("prompt-" + UUID.randomUUID() + "@example.com");
        String provider = idOf(postJson(
                owner, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
        String id = idOf(postJson(owner, "/api/v1/assistants", assistantBody("Trợ lý", prompt, provider), 201));
        return new Assistant(owner, id, provider);
    }

    private static Map<String, Object> assistantBody(String name, String prompt, String provider) {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("systemPrompt", prompt);
        body.put("chatConnectionId", provider);
        body.put("chatModel", "mock-chat");
        return body;
    }

    private void update(Assistant a, String name, String prompt) throws Exception {
        mvc.perform(put("/api/v1/assistants/" + a.id())
                        .header("Authorization", "Bearer " + a.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(assistantBody(name, prompt, a.provider()))))
                .andExpect(status().isOk());
    }

    private JsonNode history(Assistant a) throws Exception {
        return json.readTree(getOk(a.owner(), "/api/v1/assistants/" + a.id() + "/prompt-versions"));
    }

    private JsonNode experiment(Assistant a, String versionId, int percent, int expected) throws Exception {
        return json.readTree(mvc.perform(put("/api/v1/assistants/" + a.id() + "/experiment")
                        .header("Authorization", "Bearer " + a.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("versionId", versionId, "percent", percent))))
                .andExpect(status().is(expected))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
    }

    private Turn chat(Assistant a, String conversationId, String query) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("assistantId", a.id());
        body.put("message", query);
        if (conversationId != null) {
            body.put("conversationId", conversationId);
        }
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + a.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(body)))
                .andReturn();
        started.getAsyncResult(10_000);
        String sse = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return new Turn(group(CONVERSATION_ID, sse), group(MESSAGE_ID, sse), promptByQuery.get(query));
    }

    private String pinned(String conversationId) {
        return jdbc.queryForObject(
                "SELECT prompt_version_id::text FROM conversations WHERE id = ?::uuid", String.class, conversationId);
    }

    private static JsonNode byVersion(JsonNode stats, String versionId) {
        for (JsonNode node : stats) {
            if (node.get("versionId").asString().equals(versionId)) {
                return node;
            }
        }
        throw new AssertionError("không có thống kê cho " + versionId + ": " + stats);
    }

    private static String group(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        assertThat(matcher.find()).as(pattern + " trong " + text).isTrue();
        return matcher.group(1);
    }
}

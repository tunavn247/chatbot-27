package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/** CF-13: provider dự phòng của trợ lý — cấu hình, kiểm tra hợp lệ, gửi engine, chặn xoá kết nối đang dùng. */
class AssistantBackupProviderIntegrationTest extends IntegrationTestSupport {

    @Test
    void backupProviderIsValidatedStoredAndSentToTheEngine() throws Exception {
        Session s = register("backup-" + UUID.randomUUID() + "@example.com");
        String primary = connection(s, Map.of("name", "Mock", "preset", "mock", "type", "MOCK"));
        String backup = connection(
                s,
                Map.of(
                        "name", "OpenAI",
                        "preset", "openai",
                        "type", "OPENAI_COMPATIBLE",
                        "baseUrl", "https://api.openai.com/v1",
                        "apiKey", "sk-backup-1234567890"));

        // Thiếu model / trùng hệt provider chính → 400; kết nối của workspace khác → 404.
        mvc.perform(post("/api/v1/assistants")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(assistant(primary, Map.of("backupConnectionId", backup)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("backup_model_required"));
        mvc.perform(post("/api/v1/assistants")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(assistant(
                                primary, Map.of("backupConnectionId", primary, "backupChatModel", "mock-chat")))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("backup_same_as_primary"));
        Session stranger = register("backup-other-" + UUID.randomUUID() + "@example.com");
        String foreign = connection(stranger, Map.of("name", "Mock", "preset", "mock", "type", "MOCK"));
        mvc.perform(post("/api/v1/assistants")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                assistant(primary, Map.of("backupConnectionId", foreign, "backupChatModel", "x")))))
                .andExpect(status().isNotFound());

        // Cùng kết nối nhưng model khác là hợp lệ; ở đây dùng kết nối khác.
        String created = postJson(
                s,
                "/api/v1/assistants",
                assistant(primary, Map.of("backupConnectionId", backup, "backupChatModel", " gpt-4o-mini ")),
                201);
        String assistantId = idOf(created);
        assertThat(json.readTree(created).get("backupConnectionId").asString()).isEqualTo(backup);
        assertThat(json.readTree(created).get("backupChatModel").asString()).isEqualTo("gpt-4o-mini");

        ChatRequest sent = chat(s, assistantId);
        assertThat(sent.llm().model()).isEqualTo("mock-chat");
        assertThat(sent.backupLlm()).isNotNull();
        assertThat(sent.backupLlm().model()).isEqualTo("gpt-4o-mini");
        assertThat(sent.backupLlm().provider().type()).isEqualTo(ProviderType.OPENAI_COMPATIBLE);
        assertThat(sent.backupLlm().provider().apiKey()).isEqualTo("sk-backup-1234567890");
        assertThat(sent.backupLlm().maxTokens()).isEqualTo(sent.llm().maxTokens());

        // Kết nối đang làm dự phòng không xoá được.
        mvc.perform(delete("/api/v1/provider-connections/{id}", backup).header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isConflict());

        // Bỏ dự phòng (model lẻ không kèm kết nối bị bỏ qua) → engine không nhận backupLlm, xoá kết nối được.
        mvc.perform(put("/api/v1/assistants/{id}", assistantId)
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(assistant(primary, Map.of("backupChatModel", "orphan")))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.backupConnectionId").doesNotExist())
                .andExpect(jsonPath("$.backupChatModel").doesNotExist());
        assertThat(chat(s, assistantId).backupLlm()).isNull();
        mvc.perform(delete("/api/v1/provider-connections/{id}", backup).header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isNoContent());
    }

    private String connection(Session s, Map<String, Object> body) throws Exception {
        return idOf(postJson(s, "/api/v1/provider-connections", body, 201));
    }

    private static Map<String, Object> assistant(String chatConnectionId, Map<String, Object> extra) {
        Map<String, Object> body = new HashMap<>(Map.of(
                "name",
                "Trợ lý " + UUID.randomUUID(),
                "chatConnectionId",
                chatConnectionId,
                "chatModel",
                "mock-chat",
                "knowledgeBaseIds",
                List.of()));
        body.putAll(extra);
        return body;
    }

    /** Chat một lượt với engine mock; trả về {@link ChatRequest} platform đã gửi engine. */
    private ChatRequest chat(Session s, String assistantId) throws Exception {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Chào\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"provider\":\"primary\"},\"latencyMs\":1}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistantId, "message", "Xin chào"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(engine, atLeastOnce()).streamChat(captor.capture(), any());
        return captor.getAllValues().stream()
                .filter(r -> "Xin chào".equals(r.query()) && r.assistant() != null)
                .reduce((first, second) -> second)
                .orElseThrow();
    }
}

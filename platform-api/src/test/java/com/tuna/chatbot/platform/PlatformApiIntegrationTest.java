package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

/** Luồng chính của platform-api trên Postgres + Redis thật (Testcontainers). knowledge-engine được mock. */
class PlatformApiIntegrationTest extends IntegrationTestSupport {

    @Test
    void authRefreshRotationDetectsReuse() throws Exception {
        Session s = register("rotate-" + UUID.randomUUID() + "@example.com");
        assertThat(s.refresh()).isNotNull();
        assertThat(s.refresh().isHttpOnly()).isTrue();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.displayName").value("Tester"))
                .andExpect(jsonPath("$.role").value("OWNER"));

        MvcResult rotated = mvc.perform(post("/api/v1/auth/refresh").cookie(s.refresh()))
                .andExpect(status().isOk())
                .andReturn();
        Cookie next = rotated.getResponse().getCookie("refresh_token");

        // Dùng lại token cũ ⇒ thu hồi cả family, kể cả token mới.
        mvc.perform(post("/api/v1/auth/refresh").cookie(s.refresh()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("refresh_reused"));
        mvc.perform(post("/api/v1/auth/refresh").cookie(next)).andExpect(status().isUnauthorized());

        mvc.perform(get("/api/v1/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void fullKnowledgeAndChatFlow() throws Exception {
        Session s = register("flow-" + UUID.randomUUID() + "@example.com");

        // --- provider: key được mã hoá, chỉ trả hint
        String openai = postJson(
                s,
                "/api/v1/provider-connections",
                Map.of(
                        "name", "OpenAI",
                        "preset", "openai",
                        "type", "OPENAI_COMPATIBLE",
                        "baseUrl", "https://api.openai.com/v1/",
                        "apiKey", "sk-secret-value-123456",
                        "extraHeaders", Map.of("OpenAI-Organization", "org-1")),
                201);
        assertThat(openai)
                .doesNotContain("sk-secret-value-123456")
                .contains("sk-…3456")
                .contains("OpenAI-Organization");
        assertThat(openai).doesNotContain("org-1");

        String anthropicId = json.readTree(postJson(
                        s,
                        "/api/v1/provider-connections",
                        Map.of(
                                "name",
                                "Claude",
                                "preset",
                                "anthropic",
                                "type",
                                "ANTHROPIC",
                                "apiKey",
                                "sk-ant-xyz-123456"),
                        201))
                .get("id")
                .asString();
        String mockId = json.readTree(postJson(
                        s,
                        "/api/v1/provider-connections",
                        Map.of("name", "Mock", "preset", "mock", "type", "MOCK"),
                        201))
                .get("id")
                .asString();

        // --- knowledge base: Claude không làm embedding được
        postJson(
                s,
                "/api/v1/knowledge-bases",
                Map.of(
                        "name",
                        "KB",
                        "embeddingConnectionId",
                        anthropicId,
                        "embeddingModel",
                        "x",
                        "embeddingDimensions",
                        8),
                400);
        String kbId = json.readTree(postJson(
                        s,
                        "/api/v1/knowledge-bases",
                        Map.of(
                                "name",
                                "Quy chế",
                                "embeddingConnectionId",
                                mockId,
                                "embeddingModel",
                                "mock-embedding",
                                "embeddingDimensions",
                                256),
                        201))
                .get("id")
                .asString();

        // --- upload: QUEUED + job trong Redis Stream; trùng nội dung ⇒ 409; định dạng lạ ⇒ 400
        Long before = redis.opsForStream().size("ingestion:jobs");
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "quy-che.txt",
                "text/plain",
                "Điều 1. Thời gian thử việc tối đa 60 ngày.".getBytes(StandardCharsets.UTF_8));
        MvcResult uploaded = mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kbId)
                        .file(file)
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andReturn();
        String documentId = read(uploaded, "id");
        assertThat(redis.opsForStream().size("ingestion:jobs")).isEqualTo((before == null ? 0 : before) + 1);

        mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kbId)
                        .file(file)
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("duplicate_document"));
        mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kbId)
                        .file(new MockMultipartFile("file", "virus.exe", "application/octet-stream", new byte[] {1}))
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isBadRequest());

        // --- internal API cho worker
        mvc.perform(get("/internal/v1/documents/{id}/ingestion-spec", documentId))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/internal/v1/documents/{id}/ingestion-spec", documentId)
                        .header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embedding.provider.type").value("MOCK"))
                .andExpect(jsonPath("$.embedding.dimensions").value(256))
                .andExpect(jsonPath("$.chunkSize").value(500));
        mvc.perform(get("/internal/v1/documents/{id}/content", documentId).header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isOk());
        mvc.perform(post("/internal/v1/documents/{id}/ingestion-status", documentId)
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\",\"chunkCount\":3}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/knowledge-bases/{id}/documents", kbId).header("Authorization", "Bearer " + s.token()))
                .andExpect(jsonPath("$[0].status").value("READY"))
                .andExpect(jsonPath("$[0].chunkCount").value(3));

        // --- assistant
        String assistantId = json.readTree(postJson(
                        s,
                        "/api/v1/assistants",
                        Map.of(
                                "name",
                                "Trợ lý quy chế",
                                "chatConnectionId",
                                mockId,
                                "chatModel",
                                "mock-chat",
                                "knowledgeBaseIds",
                                java.util.List.of(kbId)),
                        201))
                .get("id")
                .asString();

        // kết nối đang được dùng ⇒ 409
        mvc.perform(delete("/api/v1/provider-connections/{id}", mockId).header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isConflict());

        // --- chat stream (engine mock)
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(
                            new SseEvent("sources", "{\"sources\":[{\"index\":1,\"documentName\":\"quy-che.txt\"}]}"));
                    listener.test(new SseEvent("token", "{\"delta\":\"Tối đa 60 ngày [1].\"}"));
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Tối đa 60 ngày [1].\",\"citations\":[1],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":5,\"outputTokens\":4},\"latencyMs\":7,"
                                    + "\"trace\":{\"version\":1,\"steps\":[{\"name\":\"retrieve\",\"ms\":3}]}}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());

        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(
                                Map.of("assistantId", assistantId, "message", "Thời gian thử việc tối đa?"))))
                .andExpect(request().asyncStarted())
                .andReturn();
        started.getAsyncResult(10_000);
        String sse = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(sse).contains("event:conversation").contains("event:sources").contains("event:done");
        assertThat(sse).contains("\"messageId\"");

        MvcResult conversations = mvc.perform(
                        get("/api/v1/conversations").header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].title").value("Thời gian thử việc tối đa?"))
                .andReturn();
        String conversationId = json.readTree(conversations.getResponse().getContentAsString())
                .get(0)
                .get("id")
                .asString();

        MvcResult messages = mvc.perform(get("/api/v1/conversations/{id}/messages", conversationId)
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].role").value("ASSISTANT"))
                .andExpect(jsonPath("$[1].status").value("COMPLETED"))
                .andExpect(jsonPath("$[1].citations[0]").value(1))
                .andExpect(jsonPath("$[1].sources[0].documentName").value("quy-che.txt"))
                .andReturn();
        String assistantMessageId = json.readTree(messages.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get(1)
                .get("id")
                .asString();

        postJson(s, "/api/v1/messages/" + assistantMessageId + "/feedback", Map.of("rating", "UP"), 204);
        mvc.perform(get("/api/v1/messages/{id}/trace", assistantMessageId)
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.steps[0].name").value("retrieve"));
        // Cô lập workspace cho mọi endpoint: WorkspaceIsolationIntegrationTest (CF-46).
    }
}

package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * CF-23 (FR-25): đổi model embedding của kho — nhúng lại zero-downtime (engine được mock: test đóng vai worker gọi API
 * nội bộ).
 */
class KnowledgeBaseReembedIntegrationTest extends IntegrationTestSupport {

    private static final String STREAM = "ingestion:jobs";

    private String mockProvider(Session s, String name) throws Exception {
        return idOf(postJson(
                s, "/api/v1/provider-connections", Map.of("name", name, "preset", "mock", "type", "MOCK"), 201));
    }

    private String knowledgeBase(Session s, String provider) throws Exception {
        return idOf(postJson(
                s,
                "/api/v1/knowledge-bases",
                Map.of(
                        "name",
                        "Quy chế",
                        "embeddingConnectionId",
                        provider,
                        "embeddingModel",
                        "mock-embedding",
                        "embeddingDimensions",
                        256),
                201));
    }

    private String upload(Session s, String kb, String content) throws Exception {
        MvcResult uploaded = mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kb)
                        .file(new MockMultipartFile(
                                "file", "doc.txt", "text/plain", content.getBytes(StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isCreated())
                .andReturn();
        return read(uploaded, "id");
    }

    private void markReady(String document) throws Exception {
        mvc.perform(post("/internal/v1/documents/{id}/ingestion-status", document)
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"READY\",\"chunkCount\":2}"))
                .andExpect(status().isNoContent());
    }

    private String readyDocument(Session s, String kb) throws Exception {
        String document = upload(s, kb, "Điều 1. Thử việc tối đa 60 ngày. " + UUID.randomUUID());
        markReady(document);
        return document;
    }

    private ResultActions changeEmbedding(Session s, String kb, String provider, String model, int dims)
            throws Exception {
        return mvc.perform(put("/api/v1/knowledge-bases/{id}/embedding", kb)
                .header("Authorization", "Bearer " + s.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                        "embeddingConnectionId", provider, "embeddingModel", model, "embeddingDimensions", dims))));
    }

    private ResultActions internal(String method, String url, String body) throws Exception {
        var builder = "GET".equals(method) ? get(url) : post(url);
        builder.header("X-Service-Token", SERVICE_TOKEN);
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(builder);
    }

    /** Job trong stream thuộc kho {@code kb} (theo thứ tự). */
    private List<Map<Object, Object>> jobs(String kb) {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().range(STREAM, Range.unbounded());
        return records == null
                ? List.of()
                : records.stream()
                        .map(MapRecord::getValue)
                        .filter(v -> kb.equals(v.get("knowledgeBaseId")))
                        .toList();
    }

    private Map<Object, Object> lastJob(String kb) {
        List<Map<Object, Object>> all = jobs(kb);
        assertThat(all).as("job của kho %s", kb).isNotEmpty();
        return all.getLast();
    }

    private String reembedIdOf(String kb) {
        Map<Object, Object> job = lastJob(kb);
        assertThat(job.get("type")).isEqualTo("reembed");
        return (String) job.get("reembedId");
    }

    private String assistant(Session s, String provider, String kb) throws Exception {
        return idOf(postJson(
                s,
                "/api/v1/assistants",
                Map.of(
                        "name",
                        "Trợ lý",
                        "chatConnectionId",
                        provider,
                        "chatModel",
                        "mock-chat",
                        "knowledgeBaseIds",
                        List.of(kb)),
                201));
    }

    private void chat(Session s, String assistant) throws Exception {
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Thử việc?"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());
    }

    private EmbeddingSpec lastChatEmbedding() {
        ArgumentCaptor<ChatRequest> captor = ArgumentCaptor.forClass(ChatRequest.class);
        verify(engine, atLeastOnce()).streamChat(captor.capture(), any());
        return captor.getValue().knowledgeBases().getFirst().embedding();
    }

    private void stubChat() {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"ok\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":1,\"outputTokens\":1},"
                                    + "\"latencyMs\":1,\"trace\":{\"version\":1,\"steps\":[]}}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
    }

    private void expectConflict(ResultActions result, String code) throws Exception {
        result.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value(code));
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void reembedKeepsServingOldEmbeddingThenSwapsAtomically() throws Exception {
        Session s = register("reembed-" + UUID.randomUUID() + "@example.com");
        String providerA = mockProvider(s, "Mock A");
        String providerB = mockProvider(s, "Mock B");
        String kb = knowledgeBase(s, providerA);
        String document = readyDocument(s, kb);
        String assistant = assistant(s, providerA, kb);
        stubChat();

        // --- bắt đầu: 202, kho vẫn ở embedding cũ, đích nằm ở reembed
        changeEmbedding(s, kb, providerB, " mock-embedding-v2 ", 384)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding"))
                .andExpect(jsonPath("$.embeddingDimensions").value(256))
                .andExpect(jsonPath("$.reembed.status").value("RUNNING"))
                .andExpect(jsonPath("$.reembed.embeddingConnectionId").value(providerB))
                .andExpect(jsonPath("$.reembed.embeddingModel").value("mock-embedding-v2"))
                .andExpect(jsonPath("$.reembed.embeddingDimensions").value(384))
                .andExpect(jsonPath("$.reembed.done").value(0))
                .andExpect(jsonPath("$.reembed.total").value(1));
        Map<Object, Object> job = lastJob(kb);
        assertThat(job).containsEntry("type", "reembed").doesNotContainKey("apiKey");
        String reembedId = (String) job.get("reembedId");

        // --- trong lúc RUNNING: chặn thay đổi nội dung, đọc vẫn được
        String auth = "Bearer " + s.token();
        expectConflict(
                mvc.perform(multipart("/api/v1/knowledge-bases/{id}/documents", kb)
                        .file(new MockMultipartFile("file", "x.txt", "text/plain", "mới".getBytes()))
                        .header("Authorization", auth)),
                "reembed_in_progress");
        expectConflict(
                mvc.perform(delete("/api/v1/documents/{id}", document).header("Authorization", auth)),
                "reembed_in_progress");
        expectConflict(
                mvc.perform(post("/api/v1/documents/{id}/reindex", document).header("Authorization", auth)),
                "reembed_in_progress");
        expectConflict(
                mvc.perform(post("/api/v1/knowledge-bases/{id}/reindex", kb).header("Authorization", auth)),
                "reembed_in_progress");
        expectConflict(
                mvc.perform(delete("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth)),
                "reembed_in_progress");
        expectConflict(changeEmbedding(s, kb, providerA, "mock-embedding-v3", 128), "reembed_in_progress");
        mvc.perform(post("/api/v1/knowledge-bases/reindex").header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queued").value(0))
                .andExpect(jsonPath("$.skipped").value(1));
        mvc.perform(get("/api/v1/knowledge-bases/{id}/documents", kb).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("READY"));
        // Job ingest trễ (bản sao) của kho đang nhúng lại: engine nhận 409 và bỏ qua.
        expectConflict(
                internal("GET", "/internal/v1/documents/" + document + "/ingestion-spec", null), "reembed_in_progress");
        expectConflict(
                internal(
                        "POST",
                        "/internal/v1/documents/" + document + "/ingestion-status",
                        "{\"status\":\"PROCESSING\"}"),
                "reembed_in_progress");
        assertThat(jobs(kb)).hasSize(1); // không có job ingest/nhúng lại nào khác

        // --- chat vẫn dùng embedding cũ
        chat(s, assistant);
        EmbeddingSpec during = lastChatEmbedding();
        assertThat(during.model()).isEqualTo("mock-embedding");
        assertThat(during.dimensions()).isEqualTo(256);

        // --- engine: spec (lệch mã ⇒ 409), tiến độ
        String base = "/internal/v1/knowledge-bases/" + kb + "/reembeds/";
        expectConflict(internal("GET", base + UUID.randomUUID(), null), "reembed_not_running");
        internal("GET", base + reembedId, null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reembedId").value(reembedId))
                .andExpect(jsonPath("$.knowledgeBaseId").value(kb))
                .andExpect(jsonPath("$.source.model").value("mock-embedding"))
                .andExpect(jsonPath("$.source.dimensions").value(256))
                .andExpect(jsonPath("$.target.model").value("mock-embedding-v2"))
                .andExpect(jsonPath("$.target.dimensions").value(384))
                .andExpect(jsonPath("$.target.provider.type").value("MOCK"));
        mvc.perform(get(base + reembedId)).andExpect(status().isUnauthorized()); // thiếu X-Service-Token
        internal("POST", base + reembedId + "/progress", "{\"done\":1,\"total\":1}")
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth))
                .andExpect(jsonPath("$.reembed.done").value(1))
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding"));

        // --- hoàn tất: hoán đổi nguyên tử + dọn collection cũ sau commit
        internal("POST", base + reembedId + "/complete", "{\"documents\":1,\"chunks\":2}")
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingConnectionId").value(providerB))
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding-v2"))
                .andExpect(jsonPath("$.embeddingDimensions").value(384))
                .andExpect(jsonPath("$.reembed").doesNotExist());
        assertThat(lastJob(kb))
                .containsEntry("type", "purge_embedding")
                .containsEntry("model", "mock-embedding")
                .containsEntry("dimensions", "256")
                .containsKey("workspaceId");
        expectConflict(internal("POST", base + reembedId + "/complete", "{}"), "reembed_not_running");
        expectConflict(
                internal("POST", base + reembedId + "/progress", "{\"done\":1,\"total\":1}"), "reembed_not_running");
        internal("GET", "/internal/v1/knowledge-bases/" + kb + "/embedding", null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.model").value("mock-embedding-v2"))
                .andExpect(jsonPath("$.dimensions").value(384));

        // --- chat sau hoán đổi dùng embedding mới; nội dung mở lại
        chat(s, assistant);
        EmbeddingSpec after = lastChatEmbedding();
        assertThat(after.model()).isEqualTo("mock-embedding-v2");
        assertThat(after.dimensions()).isEqualTo(384);
        upload(s, kb, "Tài liệu sau khi đổi model " + UUID.randomUUID());
    }

    @Test
    void switchesImmediatelyWithoutReadyDocumentsAndValidates() throws Exception {
        Session s = register("reembed-now-" + UUID.randomUUID() + "@example.com");
        String providerA = mockProvider(s, "Mock A");
        String providerB = mockProvider(s, "Mock B");
        String claude = idOf(postJson(
                s,
                "/api/v1/provider-connections",
                Map.of("name", "Claude", "preset", "anthropic", "type", "ANTHROPIC", "apiKey", "sk-ant-test-123456"),
                201));
        String kb = knowledgeBase(s, providerA);

        changeEmbedding(s, kb, providerA, "mock-embedding", 256)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("embedding_unchanged"));
        changeEmbedding(s, kb, claude, "claude-embed", 256)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("embedding_not_supported"));
        changeEmbedding(s, kb, providerA, "mock-embedding-v2", 0).andExpect(status().isBadRequest());
        changeEmbedding(s, kb, UUID.randomUUID().toString(), "mock-embedding-v2", 64)
                .andExpect(status().isNotFound());
        expectConflict(
                mvc.perform(post("/api/v1/knowledge-bases/{id}/embedding/retry", kb)
                        .header("Authorization", "Bearer " + s.token())),
                "no_failed_reembed");
        expectConflict(
                mvc.perform(delete("/api/v1/knowledge-bases/{id}/embedding/pending", kb)
                        .header("Authorization", "Bearer " + s.token())),
                "no_pending_embedding");

        // Kho rỗng ⇒ chuyển ngay (200), không có job nhúng lại; collection cũ được dọn.
        changeEmbedding(s, kb, providerB, "mock-embedding-v2", 128)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingConnectionId").value(providerB))
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding-v2"))
                .andExpect(jsonPath("$.embeddingDimensions").value(128))
                .andExpect(jsonPath("$.reembed").doesNotExist());
        assertThat(jobs(kb)).allMatch(j -> "purge_embedding".equals(j.get("type")));
        assertThat(lastJob(kb)).containsEntry("model", "mock-embedding").containsEntry("dimensions", "256");

        // Còn tài liệu đang chờ xử lý ⇒ 409.
        String document = upload(s, kb, "Tài liệu " + UUID.randomUUID());
        expectConflict(changeEmbedding(s, kb, providerA, "mock-embedding", 256), "documents_processing");

        // Có tài liệu READY nhưng chỉ đổi kết nối (cùng model + số chiều = cùng collection) ⇒ chuyển ngay.
        markReady(document);
        int jobsBefore = jobs(kb).size();
        changeEmbedding(s, kb, providerA, "mock-embedding-v2", 128)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingConnectionId").value(providerA))
                .andExpect(jsonPath("$.reembed").doesNotExist());
        assertThat(jobs(kb)).hasSize(jobsBefore);
    }

    @Test
    void failureKeepsOldEmbeddingAndCanBeRetriedReplacedOrCancelled() throws Exception {
        Session s = register("reembed-fail-" + UUID.randomUUID() + "@example.com");
        String provider = mockProvider(s, "Mock");
        String kb = knowledgeBase(s, provider);
        String document = readyDocument(s, kb);
        String auth = "Bearer " + s.token();
        String base = "/internal/v1/knowledge-bases/" + kb + "/reembeds/";

        changeEmbedding(s, kb, provider, "mock-embedding-v2", 384).andExpect(status().isAccepted());
        String first = reembedIdOf(kb);
        internal("POST", base + first + "/failure", "{\"error\":\"provider_auth: sai API key\"}")
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth))
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding"))
                .andExpect(jsonPath("$.reembed.status").value("FAILED"))
                .andExpect(jsonPath("$.reembed.error").value("provider_auth: sai API key"));
        expectConflict(internal("POST", base + first + "/progress", "{\"done\":0,\"total\":1}"), "reembed_not_running");
        // FAILED không chặn nội dung (kho vẫn phục vụ bằng embedding cũ).
        mvc.perform(post("/api/v1/knowledge-bases/{id}/reindex", kb).header("Authorization", auth))
                .andExpect(status().isOk());
        expectConflict(
                mvc.perform(
                        post("/api/v1/knowledge-bases/{id}/embedding/retry", kb).header("Authorization", auth)),
                "documents_processing");
        markReady(document);

        // Thử lại ⇒ lần chạy mới, mã cũ bị từ chối.
        mvc.perform(post("/api/v1/knowledge-bases/{id}/embedding/retry", kb).header("Authorization", auth))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.reembed.status").value("RUNNING"))
                .andExpect(jsonPath("$.reembed.error").doesNotExist());
        String second = reembedIdOf(kb);
        assertThat(second).isNotEqualTo(first);
        expectConflict(internal("GET", base + first, null), "reembed_not_running");
        internal("GET", base + second, null).andExpect(status().isOk());

        // Lỗi lần nữa rồi chọn đích khác ⇒ dọn đích cũ + chạy đích mới.
        internal("POST", base + second + "/failure", "{\"error\":\"embedding_dimension_mismatch\"}")
                .andExpect(status().isNoContent());
        changeEmbedding(s, kb, provider, "mock-embedding-v3", 128)
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.reembed.embeddingModel").value("mock-embedding-v3"));
        List<Map<Object, Object>> all = jobs(kb);
        assertThat(all.get(all.size() - 2))
                .containsEntry("type", "purge_embedding")
                .containsEntry("model", "mock-embedding-v2")
                .containsEntry("dimensions", "384");
        String third = reembedIdOf(kb);

        // Huỷ ⇒ giữ embedding cũ, dọn point dở dang ở đích, callback của lần chạy bị từ chối.
        mvc.perform(delete("/api/v1/knowledge-bases/{id}/embedding/pending", kb).header("Authorization", auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding"))
                .andExpect(jsonPath("$.reembed").doesNotExist());
        assertThat(lastJob(kb))
                .containsEntry("type", "purge_embedding")
                .containsEntry("model", "mock-embedding-v3")
                .containsEntry("dimensions", "128");
        expectConflict(internal("POST", base + third + "/complete", "{}"), "reembed_not_running");
        expectConflict(internal("POST", base + third + "/failure", "{\"error\":\"x\"}"), "reembed_not_running");
        mvc.perform(get("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth))
                .andExpect(jsonPath("$.embeddingModel").value("mock-embedding"));

        // Xoá kho có đích FAILED ⇒ dọn point dở dang ở collection đích.
        changeEmbedding(s, kb, provider, "mock-embedding-v4", 64).andExpect(status().isAccepted());
        internal("POST", base + reembedIdOf(kb) + "/failure", "{\"error\":\"x\"}")
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/knowledge-bases/{id}", kb).header("Authorization", auth))
                .andExpect(status().isNoContent());
        assertThat(lastJob(kb)).containsEntry("type", "purge_embedding").containsEntry("model", "mock-embedding-v4");
        internal("GET", "/internal/v1/knowledge-bases/" + kb + "/embedding", null)
                .andExpect(status().isNotFound());
        internal("GET", base + UUID.randomUUID(), null).andExpect(status().isNotFound());
    }
}

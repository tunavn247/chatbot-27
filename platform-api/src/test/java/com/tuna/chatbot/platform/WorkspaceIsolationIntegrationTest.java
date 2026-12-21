package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * CF-46: cô lập workspace cho <b>mọi</b> endpoint {@code /api/v1/**}. Danh sách endpoint lấy từ
 * {@link RequestMappingHandlerMapping} nên endpoint mới tự động được kiểm tra; endpoint mới có biến đường dẫn thuộc loại
 * tài nguyên lạ, hoặc nhận body mà chưa có body mẫu, sẽ làm test đỏ cho tới khi được khai báo ở đây.
 *
 * <p>Workspace A tạo đủ loại tài nguyên; workspace B gọi từng endpoint bằng id của A và phải nhận 404 (không lộ sự tồn
 * tại), không có tác dụng phụ (engine không bị gọi, không job mới, dữ liệu A nguyên vẹn), và không response nào của B
 * chứa dữ liệu của A.
 */
class WorkspaceIsolationIntegrationTest extends IntegrationTestSupport {

    private static final String MULTIPART = "<multipart>";
    private static final String NO_BODY = "<none>";

    @Test
    void everyEndpointIsScopedToTheCallersWorkspace() throws Exception {
        Session owner = register("owner-" + UUID.randomUUID() + "@example.com");
        Map<String, String> ownerIds = createOwnerResources(owner);

        Session intruder = register("intruder-" + UUID.randomUUID() + "@example.com");
        String intruderProvider = idOf(postJson(
                intruder,
                "/api/v1/provider-connections",
                Map.of("name", "Mock", "preset", "mock", "type", "MOCK"),
                201));
        Map<String, String> bodies = sampleBodies(intruderProvider);
        Long jobsBefore = redis.opsForStream().size("ingestion:jobs");

        // --- 1. Mọi endpoint có id trên đường dẫn: id của A ⇒ 404
        List<Endpoint> endpoints = discoverEndpoints();
        List<Endpoint> withId =
                endpoints.stream().filter(e -> e.pattern().contains("{")).toList();
        assertThat(withId).as("phát hiện endpoint qua handler mapping").hasSizeGreaterThanOrEqualTo(20);

        List<String> leaks = new ArrayList<>();
        for (Endpoint endpoint : withId) {
            String url = expand(endpoint, ownerIds);
            MvcResult result =
                    mvc.perform(requestFor(endpoint, url, bodies, intruder)).andReturn();
            int code = result.getResponse().getStatus();
            String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
            if (code != 404 || body.contains(MARKER)) {
                leaks.add(endpoint.key() + " → " + code + " " + body);
            }
        }
        assertThat(leaks)
                .as("endpoint không trả 404 cho tài nguyên của workspace khác")
                .isEmpty();

        // --- 2. Id của A nằm trong body (tham chiếu chéo) ⇒ bị từ chối, không tạo gì
        String ownerProvider = ownerIds.get("provider-connections");
        expectDenied(
                intruder,
                "/api/v1/knowledge-bases",
                Map.of(
                        "name",
                        "x",
                        "embeddingConnectionId",
                        ownerProvider,
                        "embeddingModel",
                        "mock-embedding",
                        "embeddingDimensions",
                        256));
        expectDenied(
                intruder,
                "/api/v1/assistants",
                Map.of("name", "x", "chatConnectionId", ownerProvider, "chatModel", "mock-chat"));
        expectDenied(
                intruder,
                "/api/v1/assistants",
                Map.of(
                        "name",
                        "x",
                        "chatConnectionId",
                        intruderProvider,
                        "chatModel",
                        "mock-chat",
                        "knowledgeBaseIds",
                        List.of(ownerIds.get("knowledge-bases"))));
        expectDenied(
                intruder,
                "/api/v1/assistants",
                Map.of(
                        "name",
                        "x",
                        "chatConnectionId",
                        intruderProvider,
                        "chatModel",
                        "mock-chat",
                        "rerankConnectionId",
                        ownerProvider,
                        "rerankModel",
                        "rerank-x"));
        expectDenied(
                intruder,
                "/api/v1/chat/stream",
                Map.of("assistantId", ownerIds.get("assistants"), "message", "Cho tôi xem tài liệu"));
        String intruderAssistant = idOf(postJson(
                intruder,
                "/api/v1/assistants",
                Map.of("name", "Của B", "chatConnectionId", intruderProvider, "chatModel", "mock-chat"),
                201));
        expectDenied(
                intruder,
                "/api/v1/chat/stream",
                Map.of(
                        "assistantId",
                        intruderAssistant,
                        "conversationId",
                        ownerIds.get("conversations"),
                        "message",
                        "Tiếp tục hội thoại"));

        // --- 3. Endpoint danh sách / không có id: không lộ dữ liệu của A
        for (Endpoint endpoint : endpoints) {
            if (endpoint.method() != HttpMethod.GET || endpoint.pattern().contains("{")) {
                continue;
            }
            String body = mvc.perform(get(endpoint.pattern()).header("Authorization", "Bearer " + intruder.token()))
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString(StandardCharsets.UTF_8);
            assertThat(body).as(endpoint.key()).doesNotContain(MARKER);
            ownerIds.values().forEach(id -> assertThat(body).as(endpoint.key()).doesNotContain(id));
        }
        assertThat(listSize(intruder, "/api/v1/assistants")).isEqualTo(1);
        assertThat(listSize(intruder, "/api/v1/knowledge-bases")).isZero();

        // --- 4. Không có tác dụng phụ
        verify(engine, times(1)).streamChat(any(), any()); // chỉ lượt chat của A
        verify(engine, never()).deleteDocument(any());
        verify(engine, never()).listChunks(any(), anyInt(), anyInt());
        verify(engine, never()).testProvider(any());
        verify(engine, never()).listModels(any());
        assertThat(redis.opsForStream().size("ingestion:jobs")).isEqualTo(jobsBefore);

        for (String url : List.of(
                "/api/v1/provider-connections/" + ownerProvider,
                "/api/v1/knowledge-bases/" + ownerIds.get("knowledge-bases"),
                "/api/v1/assistants/" + ownerIds.get("assistants"))) {
            String body = getOk(owner, url);
            assertThat(body).as(url).contains(MARKER);
        }
        assertThat(getOk(owner, "/api/v1/knowledge-bases/" + ownerIds.get("knowledge-bases") + "/documents"))
                .contains("\"status\":\"READY\"");
        assertThat(listSize(owner, "/api/v1/conversations/" + ownerIds.get("conversations") + "/messages"))
                .isEqualTo(2);
        String members = getOk(owner, "/api/v1/workspace/members");
        assertThat(members).contains(ownerIds.get("members")).contains("\"role\":\"MEMBER\"");
        assertThat(getOk(owner, "/api/v1/workspace/invitations"))
                .contains(ownerIds.get("invitations"))
                .contains("\"status\":\"PENDING\"");
    }

    // ---------------------------------------------------------------------------------------------------------------

    /** Body hợp lệ (dùng tài nguyên của chính B) để 404 đến từ kiểm tra workspace, không phải từ validation 400. */
    private Map<String, String> sampleBodies(String intruderProvider) throws Exception {
        Map<String, String> bodies = new LinkedHashMap<>();
        bodies.put(
                "PUT /api/v1/assistants/{id}",
                json.writeValueAsString(
                        Map.of("name", "hijack", "chatConnectionId", intruderProvider, "chatModel", "mock-chat")));
        bodies.put("PUT /api/v1/knowledge-bases/{id}", json.writeValueAsString(Map.of("name", "hijack")));
        // CF-37: thử nghiệm A/B / khôi phục prompt trên trợ lý của A ⇒ 404 từ kiểm tra trợ lý.
        bodies.put(
                "PUT /api/v1/assistants/{assistantId}/experiment",
                json.writeValueAsString(Map.of("versionId", UUID.randomUUID().toString(), "percent", 50)));
        bodies.put("POST /api/v1/assistants/{assistantId}/prompt-versions/{versionId}/restore", NO_BODY);
        // CF-61: widget của A — tra widget theo workspace trước khi kiểm body ⇒ 404.
        bodies.put(
                "PUT /api/v1/widgets/{id}",
                json.writeValueAsString(Map.of(
                        "name",
                        "hijack",
                        "assistantId",
                        UUID.randomUUID().toString(),
                        "allowedOrigins",
                        List.of("https://evil.example.com"))));
        bodies.put(
                "PUT /api/v1/provider-connections/{id}",
                json.writeValueAsString(Map.of("name", "hijack", "preset", "mock", "type", "MOCK")));
        bodies.put(
                "POST /api/v1/provider-connections/{id}/test",
                json.writeValueAsString(Map.of("kind", "chat", "model", "mock-chat")));
        bodies.put("PATCH /api/v1/conversations/{id}", json.writeValueAsString(Map.of("title", "hijack")));
        bodies.put("POST /api/v1/messages/{id}/feedback", json.writeValueAsString(Map.of("rating", "DOWN")));
        bodies.put("PUT /api/v1/workspace/members/{id}", json.writeValueAsString(Map.of("role", "ADMIN")));
        bodies.put("POST /api/v1/knowledge-bases/{id}/reindex", NO_BODY);
        bodies.put("POST /api/v1/documents/{id}/reindex", NO_BODY);
        bodies.put("POST /api/v1/knowledge-bases/{id}/documents", MULTIPART);
        // CF-23: đổi embedding sang kết nối của chính B — 404 phải đến từ kiểm tra kho.
        bodies.put(
                "PUT /api/v1/knowledge-bases/{id}/embedding",
                json.writeValueAsString(Map.of(
                        "embeddingConnectionId",
                        intruderProvider,
                        "embeddingModel",
                        "mock-embedding-v2",
                        "embeddingDimensions",
                        384)));
        bodies.put("POST /api/v1/knowledge-bases/{id}/embedding/retry", NO_BODY);
        // CF-24: ghi đè metadata tài liệu của A — phải 404, không job đồng bộ nào.
        bodies.put(
                "PUT /api/v1/documents/{id}/metadata",
                json.writeValueAsString(Map.of("docType", "hijack", "tags", List.of("hijack"))));
        return bodies;
    }

    private static AbstractMockHttpServletRequestBuilder<?> requestFor(
            Endpoint endpoint, String url, Map<String, String> bodies, Session session) {
        String body = bodies.get(endpoint.key());
        boolean needsBody = endpoint.method() == HttpMethod.POST
                || endpoint.method() == HttpMethod.PUT
                || endpoint.method() == HttpMethod.PATCH;
        if (needsBody && body == null) {
            fail(endpoint.key() + ": chưa có body mẫu — thêm vào sampleBodies()");
        }
        AbstractMockHttpServletRequestBuilder<?> builder;
        if (MULTIPART.equals(body)) {
            builder = multipart(url)
                    .file(new MockMultipartFile(
                            "file", "x.txt", "text/plain", "intruder".getBytes(StandardCharsets.UTF_8)));
        } else {
            builder = request(endpoint.method(), url);
            if (body != null && !NO_BODY.equals(body)) {
                builder.contentType(MediaType.APPLICATION_JSON).content(body);
            }
        }
        return builder.header("Authorization", "Bearer " + session.token());
    }

    private void expectDenied(Session session, String url, Object body) throws Exception {
        MvcResult result = mvc.perform(post(url)
                        .header("Authorization", "Bearer " + session.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andReturn();
        assertThat(result.getResponse().getStatus())
                .as("POST %s với id của workspace khác trong body", url)
                .isIn(400, 404);
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain(MARKER);
    }
}

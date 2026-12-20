package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/** CF-24: metadata tài liệu (CRUD, chuẩn hoá, đồng bộ sang engine) + bộ lọc tài liệu của trợ lý gửi trong ChatRequest. */
class DocumentMetadataIntegrationTest extends IntegrationTestSupport {

    private static final String STREAM = "ingestion:jobs";

    private String provider(Session s) throws Exception {
        return idOf(postJson(
                s, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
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

    private MvcResult upload(Session s, String kb, Map<String, List<String>> params, int expected) throws Exception {
        var builder = multipart("/api/v1/knowledge-bases/{id}/documents", kb)
                .file(new MockMultipartFile(
                        "file",
                        "doc.txt",
                        "text/plain",
                        ("Điều 1. " + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)))
                .header("Authorization", "Bearer " + s.token());
        params.forEach((k, values) -> values.forEach(v -> builder.param(k, v)));
        return mvc.perform(builder).andExpect(status().is(expected)).andReturn();
    }

    private ResultActions putMetadata(Session s, String document, Object body) throws Exception {
        return mvc.perform(put("/api/v1/documents/{id}/metadata", document)
                .header("Authorization", "Bearer " + s.token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private void ready(String document, Integer metadataVersion) throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("status", "READY", "chunkCount", 1));
        if (metadataVersion != null) {
            body.put("metadataVersion", metadataVersion);
        }
        mvc.perform(post("/internal/v1/documents/{id}/ingestion-status", document)
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isNoContent());
    }

    /** Job đồng bộ metadata của tài liệu trong stream. */
    private List<Map<Object, Object>> metadataJobs(String document) {
        List<MapRecord<String, Object, Object>> records = redis.opsForStream().range(STREAM, Range.unbounded());
        return records == null
                ? List.of()
                : records.stream()
                        .map(MapRecord::getValue)
                        .filter(v -> "document_metadata".equals(v.get("type")) && document.equals(v.get("documentId")))
                        .toList();
    }

    private String code(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("code")
                .asString();
    }

    @Test
    void metadataIsNormalisedStoredAndSyncedToTheEngine() throws Exception {
        Session s = register("meta-" + UUID.randomUUID() + "@example.com");
        String kb = knowledgeBase(s, provider(s));

        // --- tải lên kèm metadata (multipart): chuẩn hoá tag (lowercase, gộp khoảng trắng, bỏ trùng), giữ cách viết
        // loại
        MvcResult uploaded = upload(
                s,
                kb,
                Map.of(
                        "docType", List.of("  Quy   chế "),
                        "tags", List.of("Nhân sự", " nhân  SỰ ", "Thử việc"),
                        "effectiveFrom", List.of("2026-01-01"),
                        "effectiveTo", List.of("2026-12-31")),
                201);
        String document = read(uploaded, "id");
        var view = json.readTree(uploaded.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(view.get("docType").asString()).isEqualTo("Quy chế");
        assertThat(view.get("tags").toString()).isEqualTo("[\"nhân sự\",\"thử việc\"]");
        assertThat(view.get("effectiveFrom").asString()).isEqualTo("2026-01-01");
        assertThat(view.get("effectiveTo").asString()).isEqualTo("2026-12-31");

        // --- ingestion-spec mang metadata (version 1)
        mvc.perform(get("/internal/v1/documents/{id}/ingestion-spec", document)
                        .header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metadata.docType").value("Quy chế"))
                .andExpect(jsonPath("$.metadata.tags[0]").value("nhân sự"))
                .andExpect(jsonPath("$.metadata.effectiveFrom").value("2026-01-01"))
                .andExpect(jsonPath("$.metadata.effectiveTo").value("2026-12-31"))
                .andExpect(jsonPath("$.metadata.version").value(1));
        assertThat(metadataJobs(document))
                .as("tải lên: metadata đi theo job ingest")
                .isEmpty();
        ready(document, 1);
        assertThat(metadataJobs(document))
                .as("READY cùng version ⇒ không cần đồng bộ")
                .isEmpty();

        // --- sửa (PUT ghi đè): version 2, job document_metadata sau commit, endpoint nội bộ trả bản mới nhất
        putMetadata(
                        s,
                        document,
                        Map.of("docType", "Biểu mẫu", "tags", List.of("Mẫu đơn"), "effectiveFrom", "2027-03-01"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docType").value("Biểu mẫu"))
                .andExpect(jsonPath("$.tags[0]").value("mẫu đơn"))
                .andExpect(jsonPath("$.effectiveFrom").value("2027-03-01"))
                .andExpect(jsonPath("$.effectiveTo").isEmpty());
        List<Map<Object, Object>> jobs = metadataJobs(document);
        assertThat(jobs).hasSize(1);
        assertThat(jobs.getFirst()).containsEntry("knowledgeBaseId", kb);
        mvc.perform(get("/internal/v1/documents/{id}/metadata", document).header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentId").value(document))
                .andExpect(jsonPath("$.knowledgeBaseId").value(kb))
                .andExpect(jsonPath("$.docType").value("Biểu mẫu"))
                .andExpect(jsonPath("$.tags[0]").value("mẫu đơn"))
                .andExpect(jsonPath("$.effectiveTo").isEmpty())
                .andExpect(jsonPath("$.version").value(2));
        mvc.perform(get("/internal/v1/documents/{id}/metadata", UUID.randomUUID())
                        .header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isNotFound());
        mvc.perform(get("/internal/v1/documents/{id}/metadata", document)).andExpect(status().isUnauthorized());

        // --- ingest đọc spec v2, metadata bị sửa giữa chừng (v3) ⇒ READY(v2) đẩy job đồng bộ
        putMetadata(s, document, Map.of("tags", List.of("a"))).andExpect(status().isOk());
        assertThat(metadataJobs(document)).hasSize(2);
        ready(document, 2);
        assertThat(metadataJobs(document))
                .as("READY với version cũ ⇒ đồng bộ lại")
                .hasSize(3);
        ready(document, null); // engine cũ không gửi version ⇒ không đoán
        assertThat(metadataJobs(document)).hasSize(3);

        // --- xoá metadata: body rỗng
        putMetadata(s, document, Map.of())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docType").isEmpty())
                .andExpect(jsonPath("$.tags").isEmpty())
                .andExpect(jsonPath("$.effectiveFrom").isEmpty());

        // --- facets: loại bỏ trùng không phân biệt hoa thường, tag sắp xếp
        String second = read(
                upload(s, kb, Map.of("docType", List.of("quy chế"), "tags", List.of("Nghỉ phép", "an toàn")), 201),
                "id");
        upload(s, kb, Map.of("docType", List.of("Thông báo"), "tags", List.of("an toàn")), 201);
        mvc.perform(get("/api/v1/knowledge-bases/{id}/document-facets", kb)
                        .header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docTypes.length()").value(2))
                .andExpect(jsonPath("$.docTypes[1]").value("Thông báo"))
                .andExpect(jsonPath("$.tags[0]").value("an toàn"))
                .andExpect(jsonPath("$.tags[1]").value("nghỉ phép"))
                .andExpect(jsonPath("$.tags.length()").value(2));
        mvc.perform(get("/api/v1/knowledge-bases/{id}/documents", kb).header("Authorization", "Bearer " + s.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + second + "')].tags[0]").value("nghỉ phép"));
    }

    @Test
    void invalidMetadataIsRejectedWithSpecificCodes() throws Exception {
        Session s = register("meta-bad-" + UUID.randomUUID() + "@example.com");
        String kb = knowledgeBase(s, provider(s));
        String document = read(upload(s, kb, Map.of(), 201), "id");

        assertThat(code(putMetadata(s, document, Map.of("effectiveFrom", "2026-05-01", "effectiveTo", "2026-04-30"))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("invalid_effective_range");
        List<String> manyTags = IntStream.range(0, 21).mapToObj(i -> "tag-" + i).toList();
        assertThat(code(putMetadata(s, document, Map.of("tags", manyTags))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("too_many_tags");
        assertThat(code(putMetadata(s, document, Map.of("tags", List.of("a,b")))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("invalid_tag");
        assertThat(code(putMetadata(s, document, Map.of("tags", List.of("x".repeat(51))))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("invalid_tag");
        assertThat(code(putMetadata(s, document, Map.of("docType", "y".repeat(51)))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("invalid_doc_type");
        assertThat(code(putMetadata(s, document, Map.of("effectiveFrom", "01/02/2026"))
                        .andExpect(status().isBadRequest())
                        .andReturn()))
                .isEqualTo("invalid_date");
        assertThat(code(upload(s, kb, Map.of("effectiveTo", List.of("2026-13-01")), 400)))
                .isEqualTo("invalid_date");
        assertThat(metadataJobs(document)).as("lỗi validation không tạo job").isEmpty();
        // 21 tag trùng nhau sau chuẩn hoá = 1 tag ⇒ hợp lệ
        putMetadata(
                        s,
                        document,
                        Map.of(
                                "tags",
                                IntStream.range(0, 21).mapToObj(i -> " Dup ").toList()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tags.length()").value(1));
    }

    @Test
    void metadataIsLockedWhileTheKnowledgeBaseIsReembedding() throws Exception {
        Session s = register("meta-reembed-" + UUID.randomUUID() + "@example.com");
        String provider = provider(s);
        String kb = knowledgeBase(s, provider);
        String document = read(upload(s, kb, Map.of(), 201), "id");
        ready(document, 0);
        mvc.perform(put("/api/v1/knowledge-bases/{id}/embedding", kb)
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "embeddingConnectionId",
                                provider,
                                "embeddingModel",
                                "mock-embedding-v2",
                                "embeddingDimensions",
                                384))))
                .andExpect(status().isAccepted());
        assertThat(code(putMetadata(s, document, Map.of("tags", List.of("x")))
                        .andExpect(status().isConflict())
                        .andReturn()))
                .isEqualTo("reembed_in_progress");
        assertThat(metadataJobs(document)).isEmpty();
        // Endpoint nội bộ vẫn đọc được (engine chờ khoá kho rồi mới đồng bộ).
        mvc.perform(get("/internal/v1/documents/{id}/metadata", document).header("X-Service-Token", SERVICE_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0));
    }

    @Test
    void assistantDocumentFilterIsValidatedAndSentToTheEngine() throws Exception {
        Session s = register("meta-filter-" + UUID.randomUUID() + "@example.com");
        String provider = provider(s);
        String kb = knowledgeBase(s, provider);

        Map<String, Object> base = Map.of(
                "name",
                "Trợ lý biểu mẫu",
                "chatConnectionId",
                provider,
                "chatModel",
                "mock-chat",
                "knowledgeBaseIds",
                List.of(kb));
        Map<String, Object> withFilter = new HashMap<>(base);
        withFilter.put(
                "documentFilter",
                Map.of(
                        "tags", List.of(" Nhân Sự ", "nhân sự", "Thử việc"),
                        "docTypes", List.of("Biểu mẫu", "biểu  MẪU", "Quy chế"),
                        "effectiveOnly", true));
        var created = json.readTree(postJson(s, "/api/v1/assistants", withFilter, 201));
        String filtered = created.get("id").asString();
        assertThat(created.get("documentFilter").get("tags").toString()).isEqualTo("[\"nhân sự\",\"thử việc\"]");
        assertThat(created.get("documentFilter").get("docTypes").toString()).isEqualTo("[\"Biểu mẫu\",\"Quy chế\"]");
        assertThat(created.get("documentFilter").get("effectiveOnly").asBoolean())
                .isTrue();

        // Không gửi documentFilter ⇒ không lọc (object rỗng trong view).
        var plain = json.readTree(postJson(s, "/api/v1/assistants", base, 201));
        assertThat(plain.get("documentFilter").get("tags").isEmpty()).isTrue();
        assertThat(plain.get("documentFilter").get("effectiveOnly").asBoolean()).isFalse();

        // Validation
        Map<String, Object> tooMany = new HashMap<>(base);
        tooMany.put(
                "documentFilter",
                Map.of("tags", IntStream.range(0, 21).mapToObj(i -> "t" + i).toList()));
        assertThat(json.readTree(postJson(s, "/api/v1/assistants", tooMany, 400))
                        .get("code")
                        .asString())
                .isEqualTo("too_many_tags");
        Map<String, Object> longType = new HashMap<>(base);
        longType.put("documentFilter", Map.of("docTypes", List.of("z".repeat(51))));
        assertThat(json.readTree(postJson(s, "/api/v1/assistants", longType, 400))
                        .get("code")
                        .asString())
                .isEqualTo("invalid_doc_type");

        // ChatRequest mang bộ lọc (loại văn bản = khoá lowercase, effectiveOn = hôm nay UTC); không lọc ⇒ null.
        ChatRequest withFilterRequest = chat(s, filtered);
        var filter = withFilterRequest.retrieval().documentFilter();
        assertThat(filter).isNotNull();
        assertThat(filter.tags()).containsExactly("nhân sự", "thử việc");
        assertThat(filter.docTypes()).containsExactly("biểu mẫu", "quy chế");
        assertThat(filter.effectiveOn()).isEqualTo(LocalDate.now(ZoneOffset.UTC));
        assertThat(chat(s, plain.get("id").asString()).retrieval().documentFilter())
                .isNull();

        // PUT với documentFilter null ⇒ bỏ lọc; chỉ effectiveOnly ⇒ vẫn là bộ lọc.
        Map<String, Object> onlyEffective = new HashMap<>(base);
        onlyEffective.put("documentFilter", Map.of("effectiveOnly", true));
        mvc.perform(put("/api/v1/assistants/{id}", filtered)
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(onlyEffective)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentFilter.tags").isEmpty())
                .andExpect(jsonPath("$.documentFilter.effectiveOnly").value(true));
        var onlyDate = chat(s, filtered).retrieval().documentFilter();
        assertThat(onlyDate.tags()).isEmpty();
        assertThat(onlyDate.docTypes()).isEmpty();
        assertThat(onlyDate.effectiveOn()).isNotNull();
        mvc.perform(put("/api/v1/assistants/{id}", filtered)
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(base)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.documentFilter.effectiveOnly").value(false));
        assertThat(chat(s, filtered).retrieval().documentFilter()).isNull();
    }

    /** Chạy một lượt chat với engine giả, trả ChatRequest platform đã gửi. */
    private ChatRequest chat(Session s, String assistant) throws Exception {
        AtomicReference<ChatRequest> captured = new AtomicReference<>();
        List<String> seen = new ArrayList<>();
        doAnswer(inv -> {
                    captured.set(inv.getArgument(0));
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    seen.add("called");
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"ok\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":1,\"outputTokens\":1},"
                                    + "\"latencyMs\":1}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Mẫu đơn nghỉ?"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());
        assertThat(seen).hasSize(1);
        return captured.get();
    }
}

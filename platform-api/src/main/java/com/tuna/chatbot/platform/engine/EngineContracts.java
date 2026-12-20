package com.tuna.chatbot.platform.engine;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Hợp đồng dây giữa platform-api và knowledge-engine (camelCase JSON).
 * Spec: chatbot-docs/architecture/07-api-contracts.md — đổi ở đây phải đổi cả {@code knowledge_engine/schemas.py}.
 */
public final class EngineContracts {

    private EngineContracts() {}

    public enum ProviderType {
        OPENAI_COMPATIBLE,
        ANTHROPIC,
        MOCK
    }

    /** Thông tin kết nối đã giải mã — chỉ tồn tại trong bộ nhớ khi gọi engine. Không bao giờ log. */
    public record ProviderSpec(ProviderType type, String baseUrl, String apiKey, Map<String, String> extraHeaders) {

        public ProviderSpec {
            extraHeaders = extraHeaders == null ? Map.of() : Map.copyOf(extraHeaders);
        }

        @Override
        public String toString() {
            return "ProviderSpec[type=" + type + ", baseUrl=" + baseUrl + ", apiKey="
                    + (apiKey == null ? "null" : "***") + ", extraHeaders=" + extraHeaders.keySet() + "]";
        }
    }

    public record EmbeddingSpec(ProviderSpec provider, String model, int dimensions) {}

    public record LlmSpec(
            ProviderSpec provider, String model, BigDecimal temperature, int maxTokens, String reasoningEffort) {}

    public record RerankSpec(ProviderSpec provider, String model) {}

    public record AssistantSpec(String name, String systemPrompt, String answerMode, String fallbackMessage) {}

    /** {@code role}: "user" | "assistant". */
    public record HistoryMessage(String role, String content) {}

    public record KnowledgeBaseRef(UUID id, EmbeddingSpec embedding) {}

    /**
     * CF-24: bộ lọc tài liệu áp vào retrieval (dense + sparse + nạp chunk/neighbor). {@code tags}, {@code docTypes}:
     * any-of, đã chuẩn hoá thành khoá lowercase; {@code effectiveOn}: chỉ lấy tài liệu còn hiệu lực vào ngày này (UTC,
     * platform tính) hoặc {@code null}. Trợ lý không lọc ⇒ cả record là {@code null}.
     */
    public record DocumentFilter(List<String> tags, List<String> docTypes, LocalDate effectiveOn) {

        public DocumentFilter {
            tags = tags == null ? List.of() : List.copyOf(tags);
            docTypes = docTypes == null ? List.of() : List.copyOf(docTypes);
        }
    }

    public record RetrievalSpec(
            int topK,
            int candidateK,
            BigDecimal scoreThreshold,
            int neighborWindow,
            RerankSpec rerank,
            /* CF-24: null = không lọc */
            DocumentFilter documentFilter) {}

    public record ChatRequest(
            UUID runId,
            UUID workspaceId,
            String query,
            List<HistoryMessage> history,
            AssistantSpec assistant,
            LlmSpec llm,
            List<KnowledgeBaseRef> knowledgeBases,
            RetrievalSpec retrieval,
            /* CF-13: provider dự phòng — null nếu trợ lý không cấu hình */
            LlmSpec backupLlm) {}

    public record IngestionSpec(
            UUID documentId,
            UUID workspaceId,
            UUID knowledgeBaseId,
            String filename,
            String contentType,
            String sha256,
            int chunkSize,
            int chunkOverlap,
            EmbeddingSpec embedding,
            /* CF-24: metadata tại thời điểm cấp spec — engine gửi lại version trong READY */
            DocumentMetadata metadata) {}

    /** CF-24: metadata tài liệu. {@code version} tăng mỗi lần sửa (0 = chưa từng đặt). */
    public record DocumentMetadata(
            String docType, List<String> tags, LocalDate effectiveFrom, LocalDate effectiveTo, int version) {

        public DocumentMetadata {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /** CF-24: metadata mới nhất của tài liệu cho job {@code document_metadata} ({@code GET …/documents/{id}/metadata}). */
    public record DocumentMetadataSpec(
            UUID documentId,
            UUID workspaceId,
            UUID knowledgeBaseId,
            String docType,
            List<String> tags,
            LocalDate effectiveFrom,
            LocalDate effectiveTo,
            int version) {

        public DocumentMetadataSpec {
            tags = tags == null ? List.of() : List.copyOf(tags);
        }
    }

    /**
     * CF-23: spec một lần nhúng lại kho — {@code source} là embedding đang phục vụ (collection cũ), {@code target} là
     * đích. Engine đọc chunk đã lưu, embed bằng {@code target}, ghi vào collection đích rồi báo hoàn tất.
     */
    public record ReembedSpec(
            UUID reembedId, UUID knowledgeBaseId, UUID workspaceId, EmbeddingSpec source, EmbeddingSpec target) {}

    /** CF-23: không gian embedding hiện tại của kho (không có secret) — engine dùng để quyết định dọn point. */
    public record EmbeddingState(UUID knowledgeBaseId, UUID workspaceId, String model, int dimensions) {}

    /** {@code kind}: "chat" | "embedding". */
    /**
     * CF-28: chunk đã lưu của tài liệu (xem trước để debug ingest). CF-41: {@code injectionStatus} = {@code clean} |
     * {@code injection_risk} | {@code blocked} (không index, không vào ngữ cảnh) | {@code unscanned} (engine cũ / quét
     * tắt / ingest trước CF-41); {@code injectionRules}: id luật đã khớp.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChunkView(
            int ordinal,
            String content,
            String contextHeader,
            String headingPath,
            Integer page,
            int tokenCount,
            int overlapChars,
            String injectionStatus,
            List<String> injectionRules) {

        public ChunkView {
            injectionStatus = injectionStatus == null ? "unscanned" : injectionStatus;
            injectionRules = injectionRules == null ? List.of() : List.copyOf(injectionRules);
        }
    }

    /** {@code blockedCount}: số chunk {@code blocked} của cả tài liệu (CF-41; engine cũ không gửi → 0). */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ChunkPage(int total, List<ChunkView> chunks, Integer blockedCount) {

        public ChunkPage {
            blockedCount = blockedCount == null ? 0 : blockedCount;
        }
    }

    /** CF-18: tiêu đề hội thoại từ lượt hỏi–đáp đầu tiên. */
    public record TitleRequest(LlmSpec llm, String question, String answer) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TitleResult(String title) {}

    public record ProviderTestRequest(ProviderSpec provider, String kind, String model, Integer dimensions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderTestResult(boolean ok, long latencyMs, String message) {}

    public record ProviderModelsRequest(ProviderSpec provider) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderModelsResult(List<String> models) {}

    /** Một event SSE thô từ engine: {@code data} là JSON chưa parse (relay nguyên vẹn khi có thể). */
    public record SseEvent(String event, String data) {}
}

package com.tuna.chatbot.platform.knowledge;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.ChunkPage;
import com.tuna.chatbot.platform.engine.EngineContracts.DocumentMetadata;
import com.tuna.chatbot.platform.engine.EngineContracts.DocumentMetadataSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.IngestionSpec;
import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import com.tuna.chatbot.platform.knowledge.internal.DocumentRepository;
import com.tuna.chatbot.platform.knowledge.internal.FileStorage;
import com.tuna.chatbot.platform.knowledge.internal.FileStorage.StagedFile;
import com.tuna.chatbot.platform.knowledge.internal.IngestionQueue.DocumentMetadataChanged;
import com.tuna.chatbot.platform.knowledge.internal.IngestionQueue.DocumentQueued;
import com.tuna.chatbot.platform.knowledge.internal.KnowledgeBaseRepository;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/** Tải lên / xoá / re-index tài liệu và các thao tác nội bộ cho worker của knowledge-engine. */
@Service
public class DocumentService {

    /** Định dạng engine parse được (knowledge_engine/ingestion/parsers.py). */
    static final Map<String, String> ALLOWED_TYPES = Map.ofEntries(
            Map.entry("pdf", "application/pdf"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("markdown", "text/markdown"),
            Map.entry("html", "text/html"),
            Map.entry("htm", "text/html"),
            Map.entry("csv", "text/csv"));

    public record DocumentView(
            UUID id,
            UUID knowledgeBaseId,
            String filename,
            String contentType,
            long sizeBytes,
            String status,
            int chunkCount,
            String error,
            Instant ingestedAt,
            Instant createdAt,
            Instant updatedAt,
            /* CF-24 */
            String docType,
            List<String> tags,
            LocalDate effectiveFrom,
            LocalDate effectiveTo) {}

    /**
     * CF-24: metadata tài liệu (ghi đè toàn bộ — {@code null} = xoá). Ngày dạng chuỗi ISO {@code YYYY-MM-DD} để tải lên
     * multipart và JSON dùng chung một đường kiểm tra.
     */
    public record MetadataCommand(String docType, List<String> tags, String effectiveFrom, String effectiveTo) {

        public static final MetadataCommand EMPTY = new MetadataCommand(null, null, null, null);
    }

    /** CF-24: giá trị đang dùng trong kho — gợi ý cho ô chọn ở UI. */
    public record DocumentFacets(List<String> docTypes, List<String> tags) {}

    private record Metadata(String docType, List<String> tags, LocalDate effectiveFrom, LocalDate effectiveTo) {}

    /**
     * CF-27: kết quả lập chỉ mục lại hàng loạt. {@code skipped}: tài liệu đang chờ/đang xử lý (đã có job) hoặc thuộc kho
     * đang nhúng lại (CF-23).
     */
    public record ReindexResult(int queued, int skipped) {}

    private final DocumentRepository documents;
    private final KnowledgeBaseRepository knowledgeBases;
    private final FileStorage storage;
    private final ProviderConnectionService providers;
    private final EngineClient engine;
    private final ApplicationEventPublisher events;
    private final AuditLog audit;

    public DocumentService(
            DocumentRepository documents,
            KnowledgeBaseRepository knowledgeBases,
            FileStorage storage,
            ProviderConnectionService providers,
            EngineClient engine,
            ApplicationEventPublisher events,
            AuditLog audit) {
        this.documents = documents;
        this.knowledgeBases = knowledgeBases;
        this.storage = storage;
        this.providers = providers;
        this.engine = engine;
        this.events = events;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<DocumentView> list(UUID workspaceId, UUID knowledgeBaseId) {
        requireKnowledgeBase(workspaceId, knowledgeBaseId);
        return documents.findByWorkspaceIdAndKnowledgeBaseIdOrderByCreatedAtDesc(workspaceId, knowledgeBaseId).stream()
                .map(DocumentService::toView)
                .toList();
    }

    @Transactional
    public DocumentView upload(UUID workspaceId, UUID knowledgeBaseId, MultipartFile file) {
        return upload(workspaceId, knowledgeBaseId, file, MetadataCommand.EMPTY);
    }

    /** CF-24: tải lên kèm metadata (tuỳ chọn) — engine nhận metadata trong {@code IngestionSpec}. */
    @Transactional
    public DocumentView upload(UUID workspaceId, UUID knowledgeBaseId, MultipartFile file, MetadataCommand command) {
        KnowledgeBase kb = requireWritableKnowledgeBase(workspaceId, knowledgeBaseId);
        if (file == null || file.isEmpty()) {
            throw ApiException.badRequest("empty_file", "Tệp rỗng");
        }
        Metadata metadata = validate(command);
        String filename = sanitizeFilename(file.getOriginalFilename());
        String extension = extension(filename);
        String contentType = ALLOWED_TYPES.get(extension);
        if (contentType == null) {
            throw ApiException.badRequest(
                    "unsupported_file_type",
                    "Định dạng không hỗ trợ. Cho phép: " + String.join(", ", ALLOWED_TYPES.keySet()));
        }
        StagedFile staged;
        try (InputStream in = file.getInputStream()) {
            staged = storage.stage(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        boolean committed = false;
        try {
            if (documents.existsByKnowledgeBaseIdAndSha256(kb.getId(), staged.sha256())) {
                throw ApiException.conflict("duplicate_document", "Tài liệu này đã có trong knowledge base");
            }
            UUID id = Ids.newId();
            String key = workspaceId + "/" + kb.getId() + "/" + id;
            Document fresh = new Document(
                    id, workspaceId, kb.getId(), filename, contentType, staged.size(), staged.sha256(), key);
            if (!metadata.equals(new Metadata(null, List.of(), null, null))) {
                fresh.setMetadata(
                        metadata.docType(), metadata.tags(), metadata.effectiveFrom(), metadata.effectiveTo());
            }
            Document document = documents.saveAndFlush(fresh);
            audit.record(
                    workspaceId,
                    "document.uploaded",
                    target(document),
                    Map.of("knowledgeBaseId", kb.getId(), "knowledgeBase", kb.getName(), "size", staged.size()));
            storage.commit(staged, key);
            committed = true;
            events.publishEvent(new DocumentQueued(id));
            return toView(document);
        } finally {
            if (!committed) {
                storage.discard(staged);
            }
        }
    }

    @Transactional
    public void delete(UUID workspaceId, UUID documentId) {
        Document document = require(workspaceId, documentId);
        KnowledgeBase kb = requireWritableKnowledgeBase(workspaceId, document.getKnowledgeBaseId());
        audit.record(
                workspaceId,
                "document.deleted",
                target(document),
                Map.of("knowledgeBaseId", kb.getId(), "knowledgeBase", kb.getName()));
        engine.deleteDocument(document.getId());
        documents.delete(document);
        documents.flush();
        storage.delete(document.getStorageKey());
    }

    @Transactional
    public DocumentView reindex(UUID workspaceId, UUID documentId) {
        Document document = require(workspaceId, documentId);
        requireWritableKnowledgeBase(workspaceId, document.getKnowledgeBaseId());
        if (document.getStatus() == Document.Status.PROCESSING) {
            throw ApiException.conflict("document_processing", "Tài liệu đang được xử lý");
        }
        document.requeue();
        audit.record(workspaceId, "document.reindexed", target(document), Map.of());
        events.publishEvent(new DocumentQueued(document.getId()));
        return toView(document);
    }

    private static AuditTarget target(Document document) {
        return AuditTarget.of("document", document.getId(), document.getFilename());
    }

    /**
     * CF-24: ghi đè metadata. Sau commit engine nhận job {@code document_metadata} và tự lấy bản mới nhất (tài liệu chưa
     * index xong ⇒ engine bỏ qua, ingest mang metadata theo spec). Chặn khi kho đang nhúng lại (như mọi thay đổi nội
     * dung — CF-23).
     */
    @Transactional
    public DocumentView updateMetadata(UUID workspaceId, UUID documentId, MetadataCommand command) {
        Document document = require(workspaceId, documentId);
        requireWritableKnowledgeBase(workspaceId, document.getKnowledgeBaseId());
        Metadata metadata = validate(command);
        Metadata before = new Metadata(
                document.getDocType(), document.getTags(), document.getEffectiveFrom(), document.getEffectiveTo());
        document.setMetadata(metadata.docType(), metadata.tags(), metadata.effectiveFrom(), metadata.effectiveTo());
        if (!before.equals(metadata)) {
            // Nhãn phân loại không nhạy cảm — ghi giá trị mới để truy vết thay đổi bộ lọc truy xuất.
            Map<String, Object> details = new java.util.LinkedHashMap<>();
            details.put("docType", metadata.docType());
            details.put("tags", metadata.tags());
            details.put(
                    "effectiveFrom",
                    metadata.effectiveFrom() == null
                            ? null
                            : metadata.effectiveFrom().toString());
            details.put(
                    "effectiveTo",
                    metadata.effectiveTo() == null
                            ? null
                            : metadata.effectiveTo().toString());
            audit.record(workspaceId, "document.metadata_updated", target(document), details);
        }
        events.publishEvent(new DocumentMetadataChanged(document.getId(), document.getKnowledgeBaseId()));
        return toView(document);
    }

    /** CF-24: loại văn bản (bỏ trùng không phân biệt hoa thường) và tag đang dùng trong kho, đã sắp xếp. */
    @Transactional(readOnly = true)
    public DocumentFacets facets(UUID workspaceId, UUID knowledgeBaseId) {
        requireKnowledgeBase(workspaceId, knowledgeBaseId);
        Map<String, String> docTypes = new TreeMap<>();
        documents.distinctDocTypes(workspaceId, knowledgeBaseId).stream()
                .sorted()
                .forEach(t -> docTypes.putIfAbsent(DocumentLabels.key(t), t));
        return new DocumentFacets(List.copyOf(docTypes.values()), documents.distinctTags(workspaceId, knowledgeBaseId));
    }

    /** CF-28: xem chunk đã lập chỉ mục (không giữ transaction khi gọi engine). */
    public ChunkPage chunks(UUID workspaceId, UUID documentId, int offset, int limit) {
        Document document = require(workspaceId, documentId);
        return engine.listChunks(document.getId(), Math.max(0, offset), Math.clamp(limit, 1, 200));
    }

    /**
     * CF-27: đưa mọi tài liệu của kho vào hàng đợi lại — dùng khi dựng lại Qdrant (bảng chunks không lưu vector, engine
     * phải embed lại bằng key của platform) hoặc sau khi sửa parser/chunker. Engine luôn embed lại, không bỏ qua theo
     * checksum.
     */
    @Transactional
    public ReindexResult reindexKnowledgeBase(UUID workspaceId, UUID knowledgeBaseId) {
        KnowledgeBase kb = requireWritableKnowledgeBase(workspaceId, knowledgeBaseId);
        ReindexResult result = requeueAll(documents.findByWorkspaceIdAndKnowledgeBaseId(workspaceId, knowledgeBaseId));
        audit.record(
                workspaceId,
                "knowledge_base.reindexed",
                KnowledgeBaseService.target(kb.getId(), kb.getName()),
                Map.of("queued", result.queued(), "skipped", result.skipped()));
        return result;
    }

    /** CF-27: lập chỉ mục lại toàn bộ tài liệu của workspace (mọi kho). CF-23: bỏ qua kho đang nhúng lại. */
    @Transactional
    public ReindexResult reindexWorkspace(UUID workspaceId) {
        Set<UUID> reembedding = knowledgeBases.findForShareByWorkspaceId(workspaceId).stream()
                .filter(KnowledgeBase::isReembedRunning)
                .map(KnowledgeBase::getId)
                .collect(Collectors.toSet());
        List<Document> all = documents.findByWorkspaceId(workspaceId);
        List<Document> candidates = all.stream()
                .filter(d -> !reembedding.contains(d.getKnowledgeBaseId()))
                .toList();
        ReindexResult result = requeueAll(candidates);
        ReindexResult total = new ReindexResult(result.queued(), all.size() - result.queued());
        audit.record(
                workspaceId,
                "knowledge_base.reindexed_all",
                null,
                Map.of("queued", total.queued(), "skipped", total.skipped()));
        return total;
    }

    /** Bỏ qua QUEUED/PROCESSING: đã có job — đẩy thêm chỉ tạo việc trùng. Job gửi Redis sau commit. */
    private ReindexResult requeueAll(List<Document> candidates) {
        int queued = 0;
        for (Document document : candidates) {
            if (document.getStatus() == Document.Status.QUEUED || document.getStatus() == Document.Status.PROCESSING) {
                continue;
            }
            document.requeue();
            events.publishEvent(new DocumentQueued(document.getId()));
            queued++;
        }
        return new ReindexResult(queued, candidates.size() - queued);
    }

    // ------------------------------------------------------------------ internal API (worker)

    @Transactional(readOnly = true)
    public IngestionSpec ingestionSpec(UUID documentId) {
        Document document = documents.findById(documentId).orElseThrow(() -> ApiException.notFound("tài liệu"));
        KnowledgeBase kb = knowledgeBases
                .findById(document.getKnowledgeBaseId())
                .orElseThrow(() -> ApiException.notFound("knowledge base"));
        if (kb.isReembedRunning()) {
            // CF-23: không có job ingest hợp lệ nào trong lúc nhúng lại (chỉ có thể là bản sao trễ) — engine bỏ qua.
            throw KnowledgeBaseEmbeddingService.reembedInProgress();
        }
        var provider = providers.resolveSpec(kb.getWorkspaceId(), kb.getEmbeddingConnectionId());
        return new IngestionSpec(
                document.getId(),
                document.getWorkspaceId(),
                kb.getId(),
                document.getFilename(),
                document.getContentType(),
                document.getSha256(),
                kb.getChunkSize(),
                kb.getChunkOverlap(),
                new EmbeddingSpec(provider, kb.getEmbeddingModel(), kb.getEmbeddingDimensions()),
                new DocumentMetadata(
                        document.getDocType(),
                        document.getTags(),
                        document.getEffectiveFrom(),
                        document.getEffectiveTo(),
                        document.getMetadataVersion()));
    }

    /** CF-24: metadata mới nhất cho job đồng bộ của engine (không secret, không chặn khi nhúng lại). */
    @Transactional(readOnly = true)
    public DocumentMetadataSpec metadataSpec(UUID documentId) {
        Document d = documents.findById(documentId).orElseThrow(() -> ApiException.notFound("tài liệu"));
        return new DocumentMetadataSpec(
                d.getId(),
                d.getWorkspaceId(),
                d.getKnowledgeBaseId(),
                d.getDocType(),
                d.getTags(),
                d.getEffectiveFrom(),
                d.getEffectiveTo(),
                d.getMetadataVersion());
    }

    /** Tệp gốc cho worker (local hoặc S3). Không giữ transaction trong lúc stream. */
    public Resource content(UUID documentId) {
        Document document = documents.findById(documentId).orElseThrow(() -> ApiException.notFound("tài liệu"));
        return storage.open(document.getStorageKey()).orElseThrow(() -> ApiException.notFound("tệp gốc của tài liệu"));
    }

    @Transactional
    public void updateIngestionStatus(UUID documentId, String status, Integer chunkCount, String error) {
        updateIngestionStatus(documentId, status, chunkCount, error, null);
    }

    /**
     * CF-24: {@code metadataVersion} = version metadata trong spec engine đã dùng (gửi kèm READY). Cũ hơn hiện tại (sửa
     * metadata trong lúc đang ingest) ⇒ đẩy job đồng bộ metadata sau commit để payload hội tụ.
     */
    @Transactional
    public void updateIngestionStatus(
            UUID documentId, String status, Integer chunkCount, String error, Integer metadataVersion) {
        Document document = documents.findById(documentId).orElseThrow(() -> ApiException.notFound("tài liệu"));
        if ("PROCESSING".equals(status)) {
            // CF-23: FOR SHARE tuần tự hoá với lúc bắt đầu nhúng lại (đếm tài liệu đang xử lý dưới FOR UPDATE).
            knowledgeBases
                    .findForShare(document.getKnowledgeBaseId())
                    .filter(KnowledgeBase::isReembedRunning)
                    .ifPresent(kb -> {
                        throw KnowledgeBaseEmbeddingService.reembedInProgress();
                    });
        }
        switch (status) {
            case "PROCESSING" -> document.markProcessing();
            case "READY" -> document.markReady(chunkCount == null ? 0 : chunkCount);
            case "FAILED" -> document.markFailed(truncate(error == null ? "Lỗi không xác định" : error, 1000));
            default -> throw ApiException.badRequest("invalid_status", "Trạng thái không hợp lệ: " + status);
        }
        if ("READY".equals(status) && metadataVersion != null && metadataVersion < document.getMetadataVersion()) {
            events.publishEvent(new DocumentMetadataChanged(document.getId(), document.getKnowledgeBaseId()));
        }
    }

    // ------------------------------------------------------------------ helpers

    /** CF-23: thay đổi nội dung kho ⇒ khoá chia sẻ hàng KB và 409 nếu đang nhúng lại. */
    private KnowledgeBase requireWritableKnowledgeBase(UUID workspaceId, UUID id) {
        KnowledgeBase kb =
                knowledgeBases.findForShare(id, workspaceId).orElseThrow(() -> ApiException.notFound("knowledge base"));
        if (kb.isReembedRunning()) {
            throw KnowledgeBaseEmbeddingService.reembedInProgress();
        }
        return kb;
    }

    private KnowledgeBase requireKnowledgeBase(UUID workspaceId, UUID id) {
        return knowledgeBases
                .findByIdAndWorkspaceId(id, workspaceId)
                .orElseThrow(() -> ApiException.notFound("knowledge base"));
    }

    private Document require(UUID workspaceId, UUID id) {
        return documents.findByIdAndWorkspaceId(id, workspaceId).orElseThrow(() -> ApiException.notFound("tài liệu"));
    }

    static String sanitizeFilename(String original) {
        String name = original == null ? "" : original;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "").strip();
        if (name.isEmpty()) {
            throw ApiException.badRequest("invalid_filename", "Tên tệp không hợp lệ");
        }
        return truncate(name, 255);
    }

    static String extension(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot < 0 ? "" : filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static Metadata validate(MetadataCommand command) {
        MetadataCommand c = command == null ? MetadataCommand.EMPTY : command;
        LocalDate from = parseDate(c.effectiveFrom(), "effectiveFrom");
        LocalDate to = parseDate(c.effectiveTo(), "effectiveTo");
        if (from != null && to != null && from.isAfter(to)) {
            throw ApiException.badRequest(
                    "invalid_effective_range", "Ngày hết hiệu lực phải sau hoặc trùng ngày bắt đầu hiệu lực");
        }
        return new Metadata(DocumentLabels.docType(c.docType()), DocumentLabels.tags(c.tags()), from, to);
    }

    private static LocalDate parseDate(String value, String field) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.strip());
        } catch (DateTimeParseException e) {
            throw ApiException.badRequest("invalid_date", field + " phải có dạng YYYY-MM-DD");
        }
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static DocumentView toView(Document d) {
        return new DocumentView(
                d.getId(),
                d.getKnowledgeBaseId(),
                d.getFilename(),
                d.getContentType(),
                d.getSizeBytes(),
                d.getStatus().name(),
                d.getChunkCount(),
                d.getError(),
                d.getIngestedAt(),
                d.getCreatedAt(),
                d.getUpdatedAt(),
                d.getDocType(),
                d.getTags(),
                d.getEffectiveFrom(),
                d.getEffectiveTo());
    }
}

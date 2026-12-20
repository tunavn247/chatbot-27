package com.tuna.chatbot.platform.knowledge.api;

import com.tuna.chatbot.platform.engine.EngineContracts.ChunkPage;
import com.tuna.chatbot.platform.knowledge.DocumentService;
import com.tuna.chatbot.platform.knowledge.DocumentService.DocumentFacets;
import com.tuna.chatbot.platform.knowledge.DocumentService.DocumentView;
import com.tuna.chatbot.platform.knowledge.DocumentService.MetadataCommand;
import com.tuna.chatbot.platform.knowledge.DocumentService.ReindexResult;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseEmbeddingService;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseEmbeddingService.ChangeEmbeddingCommand;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService.CreateCommand;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService.KnowledgeBaseView;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@Tag(name = "knowledge")
@RestController
@RequestMapping("/api/v1")
public class KnowledgeController {

    public record CreateKnowledgeBaseRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 1000) String description,
            @NotNull UUID embeddingConnectionId,
            @NotBlank @Size(max = 200) String embeddingModel,
            @NotNull @Min(1) @Max(16384) Integer embeddingDimensions,
            @Min(100) @Max(4000) Integer chunkSize,
            @Min(0) @Max(1000) Integer chunkOverlap) {}

    public record UpdateKnowledgeBaseRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 1000) String description) {}

    /** CF-23: đích embedding mới. */
    public record ChangeEmbeddingRequest(
            @NotNull UUID embeddingConnectionId,
            @NotBlank @Size(max = 200) String embeddingModel,
            @NotNull @Min(1) @Max(16384) Integer embeddingDimensions) {}

    /** CF-24: metadata tài liệu — giới hạn chi tiết (≤ 50 ký tự, ≤ 20 tag) kiểm tra ở DocumentLabels. */
    public record DocumentMetadataRequest(
            @Size(max = 200) String docType,
            @Size(max = 100) List<@Size(max = 200) String> tags,
            @Size(max = 20) String effectiveFrom,
            @Size(max = 20) String effectiveTo) {}

    private final KnowledgeBaseService knowledgeBases;
    private final KnowledgeBaseEmbeddingService embeddings;
    private final DocumentService documents;

    public KnowledgeController(
            KnowledgeBaseService knowledgeBases, KnowledgeBaseEmbeddingService embeddings, DocumentService documents) {
        this.knowledgeBases = knowledgeBases;
        this.embeddings = embeddings;
        this.documents = documents;
    }

    @GetMapping("/knowledge-bases")
    public List<KnowledgeBaseView> list(CurrentUser user) {
        return knowledgeBases.list(user.workspaceId());
    }

    @PostMapping("/knowledge-bases")
    @ResponseStatus(HttpStatus.CREATED)
    public KnowledgeBaseView create(CurrentUser user, @Valid @RequestBody CreateKnowledgeBaseRequest r) {
        return knowledgeBases.create(
                user.workspaceId(),
                new CreateCommand(
                        r.name(),
                        r.description(),
                        r.embeddingConnectionId(),
                        r.embeddingModel(),
                        r.embeddingDimensions(),
                        r.chunkSize(),
                        r.chunkOverlap()));
    }

    @GetMapping("/knowledge-bases/{id}")
    public KnowledgeBaseView get(CurrentUser user, @PathVariable UUID id) {
        return knowledgeBases.get(user.workspaceId(), id);
    }

    @PutMapping("/knowledge-bases/{id}")
    public KnowledgeBaseView update(
            CurrentUser user, @PathVariable UUID id, @Valid @RequestBody UpdateKnowledgeBaseRequest r) {
        return knowledgeBases.update(user.workspaceId(), id, r.name(), r.description());
    }

    @DeleteMapping("/knowledge-bases/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser user, @PathVariable UUID id) {
        knowledgeBases.delete(user.workspaceId(), id);
    }

    /**
     * CF-23: đổi embedding. 200 = đã chuyển ngay (chưa có tài liệu READY / chỉ đổi kết nối cùng model + số chiều); 202 =
     * đang nhúng lại ({@code reembed.status = RUNNING}), kho vẫn dùng embedding cũ tới khi xong.
     */
    @PutMapping("/knowledge-bases/{id}/embedding")
    public ResponseEntity<KnowledgeBaseView> changeEmbedding(
            CurrentUser user, @PathVariable UUID id, @Valid @RequestBody ChangeEmbeddingRequest r) {
        KnowledgeBaseView view = embeddings.change(
                user.workspaceId(),
                id,
                new ChangeEmbeddingCommand(r.embeddingConnectionId(), r.embeddingModel(), r.embeddingDimensions()));
        return ResponseEntity.status(view.reembed() == null ? HttpStatus.OK : HttpStatus.ACCEPTED)
                .body(view);
    }

    /** CF-23: chạy lại lần nhúng lại FAILED (cùng đích). */
    @PostMapping("/knowledge-bases/{id}/embedding/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public KnowledgeBaseView retryEmbedding(CurrentUser user, @PathVariable UUID id) {
        return embeddings.retry(user.workspaceId(), id);
    }

    /** CF-23: huỷ đổi embedding đang chờ (RUNNING/FAILED) — kho giữ embedding hiện tại. */
    @DeleteMapping("/knowledge-bases/{id}/embedding/pending")
    public KnowledgeBaseView cancelEmbedding(CurrentUser user, @PathVariable UUID id) {
        return embeddings.cancel(user.workspaceId(), id);
    }

    @PostMapping("/knowledge-bases/reindex")
    public ReindexResult reindexAll(CurrentUser user) {
        return documents.reindexWorkspace(user.workspaceId());
    }

    @PostMapping("/knowledge-bases/{id}/reindex")
    public ReindexResult reindexKnowledgeBase(CurrentUser user, @PathVariable UUID id) {
        return documents.reindexKnowledgeBase(user.workspaceId(), id);
    }

    @GetMapping("/knowledge-bases/{id}/documents")
    public List<DocumentView> documents(CurrentUser user, @PathVariable UUID id) {
        return documents.list(user.workspaceId(), id);
    }

    /** CF-24: field metadata tuỳ chọn — {@code tags} lặp lại nhiều lần; ngày dạng {@code YYYY-MM-DD}. */
    @PostMapping(path = "/knowledge-bases/{id}/documents", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public DocumentView upload(
            CurrentUser user,
            @PathVariable UUID id,
            @RequestPart("file") MultipartFile file,
            @RequestParam(required = false) String docType,
            @RequestParam(required = false) List<String> tags,
            @RequestParam(required = false) String effectiveFrom,
            @RequestParam(required = false) String effectiveTo) {
        return documents.upload(
                user.workspaceId(), id, file, new MetadataCommand(docType, tags, effectiveFrom, effectiveTo));
    }

    /** CF-24: ghi đè metadata tài liệu (thiếu/null = xoá). */
    @PutMapping("/documents/{id}/metadata")
    public DocumentView updateMetadata(
            CurrentUser user, @PathVariable UUID id, @Valid @RequestBody DocumentMetadataRequest r) {
        return documents.updateMetadata(
                user.workspaceId(), id, new MetadataCommand(r.docType(), r.tags(), r.effectiveFrom(), r.effectiveTo()));
    }

    /** CF-24: loại văn bản / tag đang dùng trong kho (gợi ý cho UI). */
    @GetMapping("/knowledge-bases/{id}/document-facets")
    public DocumentFacets documentFacets(CurrentUser user, @PathVariable UUID id) {
        return documents.facets(user.workspaceId(), id);
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDocument(CurrentUser user, @PathVariable UUID id) {
        documents.delete(user.workspaceId(), id);
    }

    @GetMapping("/documents/{id}/chunks")
    public ChunkPage chunks(
            CurrentUser user,
            @PathVariable UUID id,
            @RequestParam(defaultValue = "0") int offset,
            @RequestParam(defaultValue = "50") int limit) {
        return documents.chunks(user.workspaceId(), id, offset, limit);
    }

    @PostMapping("/documents/{id}/reindex")
    public DocumentView reindex(CurrentUser user, @PathVariable UUID id) {
        return documents.reindex(user.workspaceId(), id);
    }
}

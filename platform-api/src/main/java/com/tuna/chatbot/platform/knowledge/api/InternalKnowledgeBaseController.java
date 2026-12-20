package com.tuna.chatbot.platform.knowledge.api;

import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingState;
import com.tuna.chatbot.platform.engine.EngineContracts.ReembedSpec;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseEmbeddingService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * CF-23: internal API cho worker knowledge-engine khi nhúng lại kho — bảo vệ bởi {@code X-Service-Token}. Mọi callback
 * mang {@code reembedId}; lần chạy đã bị huỷ/thay thế/kết thúc ⇒ 409 {@code reembed_not_running} (engine dừng, không
 * ghi gì thêm); kho đã bị xoá ⇒ 404.
 */
@Hidden
@RestController
@RequestMapping("/internal/v1/knowledge-bases")
public class InternalKnowledgeBaseController {

    public record ReembedProgressRequest(
            @NotNull @Min(0) Integer done, @NotNull @Min(0) Integer total) {}

    public record ReembedCompleteRequest(
            @Min(0) Integer documents, @Min(0) Integer chunks) {}

    public record ReembedFailureRequest(@Size(max = 4000) String error) {}

    private final KnowledgeBaseEmbeddingService embeddings;

    public InternalKnowledgeBaseController(KnowledgeBaseEmbeddingService embeddings) {
        this.embeddings = embeddings;
    }

    /** Không gian embedding hiện tại (không có secret) — engine dùng khi dọn point. */
    @GetMapping("/{id}/embedding")
    public EmbeddingState embedding(@PathVariable UUID id) {
        return embeddings.embeddingState(id);
    }

    @GetMapping("/{id}/reembeds/{reembedId}")
    public ReembedSpec spec(@PathVariable UUID id, @PathVariable UUID reembedId) {
        return embeddings.reembedSpec(id, reembedId);
    }

    @PostMapping("/{id}/reembeds/{reembedId}/progress")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void progress(
            @PathVariable UUID id, @PathVariable UUID reembedId, @Valid @RequestBody ReembedProgressRequest r) {
        embeddings.progress(id, reembedId, r.done(), r.total());
    }

    @PostMapping("/{id}/reembeds/{reembedId}/complete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void complete(
            @PathVariable UUID id, @PathVariable UUID reembedId, @Valid @RequestBody ReembedCompleteRequest r) {
        embeddings.complete(id, reembedId);
    }

    @PostMapping("/{id}/reembeds/{reembedId}/failure")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void failure(
            @PathVariable UUID id, @PathVariable UUID reembedId, @Valid @RequestBody ReembedFailureRequest r) {
        embeddings.fail(id, reembedId, r.error());
    }
}

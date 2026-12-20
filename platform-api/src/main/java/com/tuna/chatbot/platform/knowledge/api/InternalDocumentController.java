package com.tuna.chatbot.platform.knowledge.api;

import com.tuna.chatbot.platform.engine.EngineContracts.DocumentMetadataSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.IngestionSpec;
import com.tuna.chatbot.platform.knowledge.DocumentService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Internal API cho worker knowledge-engine — bảo vệ bởi {@code X-Service-Token} (ServiceTokenFilter). */
@Hidden
@RestController
@RequestMapping("/internal/v1/documents")
public class InternalDocumentController {

    /** CF-24 {@code metadataVersion}: version metadata trong spec engine đã dùng (kèm READY; engine cũ không gửi). */
    public record IngestionStatusRequest(
            @NotBlank String status,
            @Min(0) Integer chunkCount,
            @Size(max = 4000) String error,
            @Min(0) Integer metadataVersion) {}

    private final DocumentService documents;

    public InternalDocumentController(DocumentService documents) {
        this.documents = documents;
    }

    @GetMapping("/{id}/ingestion-spec")
    public IngestionSpec spec(@PathVariable UUID id) {
        return documents.ingestionSpec(id);
    }

    @GetMapping("/{id}/content")
    public ResponseEntity<Resource> content(@PathVariable UUID id) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(documents.content(id));
    }

    @PostMapping("/{id}/ingestion-status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void status(@PathVariable UUID id, @Valid @RequestBody IngestionStatusRequest request) {
        documents.updateIngestionStatus(
                id, request.status(), request.chunkCount(), request.error(), request.metadataVersion());
    }

    /** CF-24: metadata mới nhất cho job {@code document_metadata} — 404 = tài liệu đã xoá. */
    @GetMapping("/{id}/metadata")
    public DocumentMetadataSpec metadata(@PathVariable UUID id) {
        return documents.metadataSpec(id);
    }
}

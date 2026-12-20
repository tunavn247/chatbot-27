package com.tuna.chatbot.platform.knowledge.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Tài liệu gốc. Vòng đời: QUEUED → PROCESSING → READY | FAILED (reindex đưa về QUEUED). */
@Entity
@Table(name = "documents")
public class Document {

    public enum Status {
        QUEUED,
        PROCESSING,
        READY,
        FAILED
    }

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "knowledge_base_id", nullable = false)
    private UUID knowledgeBaseId;

    @Column(nullable = false)
    private String filename;

    @Column(name = "content_type")
    private String contentType;

    @Column(name = "size_bytes", nullable = false)
    private long sizeBytes;

    @Column(nullable = false)
    private String sha256;

    @Column(name = "storage_key", nullable = false)
    private String storageKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "chunk_count", nullable = false)
    private int chunkCount;

    private String error;

    @Column(name = "ingested_at")
    private Instant ingestedAt;

    /** CF-24: loại văn bản (giữ cách viết hiển thị). */
    @Column(name = "doc_type")
    private String docType;

    /** CF-24: tag đã chuẩn hoá (lowercase, không trùng). Thay cả mảng khi sửa (dirty checking theo tham chiếu). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "tags", nullable = false, columnDefinition = "text[]")
    private String[] tags = new String[0];

    @Column(name = "effective_from")
    private LocalDate effectiveFrom;

    @Column(name = "effective_to")
    private LocalDate effectiveTo;

    /** CF-24: tăng mỗi lần sửa metadata — engine dùng để bỏ job cũ / phát hiện ingest dùng metadata lỗi thời. */
    @Column(name = "metadata_version", nullable = false)
    private int metadataVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Document() {}

    public Document(
            UUID id,
            UUID workspaceId,
            UUID knowledgeBaseId,
            String filename,
            String contentType,
            long sizeBytes,
            String sha256,
            String storageKey) {
        this.id = id;
        this.workspaceId = workspaceId;
        this.knowledgeBaseId = knowledgeBaseId;
        this.filename = filename;
        this.contentType = contentType;
        this.sizeBytes = sizeBytes;
        this.sha256 = sha256;
        this.storageKey = storageKey;
        this.status = Status.QUEUED;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void requeue() {
        this.status = Status.QUEUED;
        this.error = null;
        this.updatedAt = Instant.now();
    }

    public void markProcessing() {
        this.status = Status.PROCESSING;
        this.error = null;
        this.updatedAt = Instant.now();
    }

    public void markReady(int chunkCount) {
        this.status = Status.READY;
        this.chunkCount = chunkCount;
        this.error = null;
        this.ingestedAt = Instant.now();
        this.updatedAt = ingestedAt;
    }

    public void markFailed(String error) {
        this.status = Status.FAILED;
        this.error = error;
        this.updatedAt = Instant.now();
    }

    /**
     * CF-24: ghi đè toàn bộ metadata (giá trị đã được service chuẩn hoá/kiểm tra). Không đổi {@code updatedAt} — cột đó
     * còn dùng để phát hiện tài liệu kẹt QUEUED/PROCESSING (CF-20).
     */
    public void setMetadata(String docType, List<String> tags, LocalDate effectiveFrom, LocalDate effectiveTo) {
        this.docType = docType;
        this.tags = tags.toArray(String[]::new);
        this.effectiveFrom = effectiveFrom;
        this.effectiveTo = effectiveTo;
        this.metadataVersion++;
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public UUID getKnowledgeBaseId() {
        return knowledgeBaseId;
    }

    public String getFilename() {
        return filename;
    }

    public String getContentType() {
        return contentType;
    }

    public long getSizeBytes() {
        return sizeBytes;
    }

    public String getSha256() {
        return sha256;
    }

    public String getStorageKey() {
        return storageKey;
    }

    public Status getStatus() {
        return status;
    }

    public int getChunkCount() {
        return chunkCount;
    }

    public String getError() {
        return error;
    }

    public Instant getIngestedAt() {
        return ingestedAt;
    }

    public String getDocType() {
        return docType;
    }

    public List<String> getTags() {
        return tags == null ? List.of() : List.of(tags);
    }

    public LocalDate getEffectiveFrom() {
        return effectiveFrom;
    }

    public LocalDate getEffectiveTo() {
        return effectiveTo;
    }

    public int getMetadataVersion() {
        return metadataVersion;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

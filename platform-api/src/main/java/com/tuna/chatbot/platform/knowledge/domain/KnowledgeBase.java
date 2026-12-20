package com.tuna.chatbot.platform.knowledge.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.DynamicUpdate;

/**
 * Knowledge base: tập tài liệu dùng chung một không gian embedding (connection + model + dimensions).
 *
 * <p>CF-23: đổi embedding khi đã có tài liệu ⇒ lưu đích ở {@code pending*} + trạng thái nhúng lại; KB vẫn dùng
 * embedding hiện tại cho tới khi {@link #completeReembed()} hoán đổi. {@link DynamicUpdate}: đổi tên/mô tả song song
 * với callback của engine không ghi đè cột embedding bằng giá trị cũ.
 */
@Entity
@Table(name = "knowledge_bases")
@DynamicUpdate
public class KnowledgeBase {

    /** Vòng đời nhúng lại (CF-23): không có ⇄ RUNNING → (hoàn tất ⇒ không có) | FAILED → RUNNING (thử lại). */
    public enum ReembedStatus {
        RUNNING,
        FAILED
    }

    /** Một không gian embedding (đích đang chờ hoặc hiện tại). */
    public record EmbeddingTarget(UUID connectionId, String model, int dimensions) {

        /** Cùng model + số chiều ⇒ cùng collection Qdrant (engine đặt tên collection theo model + dims). */
        public boolean sameSpace(String otherModel, int otherDimensions) {
            return model.equals(otherModel) && dimensions == otherDimensions;
        }
    }

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(name = "embedding_connection_id", nullable = false)
    private UUID embeddingConnectionId;

    @Column(name = "embedding_model", nullable = false)
    private String embeddingModel;

    @Column(name = "embedding_dimensions", nullable = false)
    private int embeddingDimensions;

    @Column(name = "chunk_size", nullable = false)
    private int chunkSize;

    @Column(name = "chunk_overlap", nullable = false)
    private int chunkOverlap;

    @Column(name = "pending_embedding_connection_id")
    private UUID pendingEmbeddingConnectionId;

    @Column(name = "pending_embedding_model")
    private String pendingEmbeddingModel;

    @Column(name = "pending_embedding_dimensions")
    private Integer pendingEmbeddingDimensions;

    @Column(name = "reembed_id")
    private UUID reembedId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reembed_status")
    private ReembedStatus reembedStatus;

    @Column(name = "reembed_done", nullable = false)
    private int reembedDone;

    @Column(name = "reembed_total", nullable = false)
    private int reembedTotal;

    @Column(name = "reembed_error")
    private String reembedError;

    @Column(name = "reembed_started_at")
    private Instant reembedStartedAt;

    @Column(name = "reembed_updated_at")
    private Instant reembedUpdatedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected KnowledgeBase() {}

    public KnowledgeBase(
            UUID workspaceId,
            String name,
            String description,
            UUID embeddingConnectionId,
            String embeddingModel,
            int embeddingDimensions,
            int chunkSize,
            int chunkOverlap) {
        this.id = Ids.newId();
        this.workspaceId = workspaceId;
        this.name = name;
        this.description = description;
        this.embeddingConnectionId = embeddingConnectionId;
        this.embeddingModel = embeddingModel;
        this.embeddingDimensions = embeddingDimensions;
        this.chunkSize = chunkSize;
        this.chunkOverlap = chunkOverlap;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void rename(String name, String description) {
        this.name = name;
        this.description = description;
        this.updatedAt = Instant.now();
    }

    // ------------------------------------------------------------------ CF-23: đổi embedding

    public EmbeddingTarget currentEmbedding() {
        return new EmbeddingTarget(embeddingConnectionId, embeddingModel, embeddingDimensions);
    }

    /** Đích đang chờ (RUNNING/FAILED) hoặc {@code null}. */
    public EmbeddingTarget pendingEmbedding() {
        return reembedStatus == null
                ? null
                : new EmbeddingTarget(pendingEmbeddingConnectionId, pendingEmbeddingModel, pendingEmbeddingDimensions);
    }

    public boolean isReembedRunning() {
        return reembedStatus == ReembedStatus.RUNNING;
    }

    /** Lần chạy {@code id} còn hiệu lực (chưa bị huỷ/thay bằng lần chạy mới, chưa xong/lỗi). */
    public boolean isRunningReembed(UUID id) {
        return isReembedRunning() && reembedId != null && reembedId.equals(id);
    }

    /** Chuyển ngay (kho chưa có tài liệu READY, hoặc chỉ đổi kết nối trong cùng không gian) — bỏ mọi đích đang chờ. */
    public void switchEmbedding(UUID connectionId, String model, int dimensions) {
        this.embeddingConnectionId = connectionId;
        this.embeddingModel = model;
        this.embeddingDimensions = dimensions;
        clearReembed();
    }

    /** Bắt đầu nhúng lại tới đích mới; trả mã lần chạy. */
    public UUID startReembed(UUID connectionId, String model, int dimensions, int total) {
        this.pendingEmbeddingConnectionId = connectionId;
        this.pendingEmbeddingModel = model;
        this.pendingEmbeddingDimensions = dimensions;
        return restartReembed(total);
    }

    /** Chạy lại (sau FAILED) với cùng đích — mã mới để callback của lần chạy cũ bị từ chối. */
    public UUID restartReembed(int total) {
        Instant now = Instant.now();
        this.reembedId = Ids.newId();
        this.reembedStatus = ReembedStatus.RUNNING;
        this.reembedDone = 0;
        this.reembedTotal = Math.max(0, total);
        this.reembedError = null;
        this.reembedStartedAt = now;
        this.reembedUpdatedAt = now;
        this.updatedAt = now;
        return reembedId;
    }

    public void reembedProgress(int done, int total) {
        this.reembedTotal = Math.max(0, total);
        this.reembedDone = Math.clamp(done, 0, reembedTotal);
        this.reembedUpdatedAt = Instant.now();
    }

    /** Hoán đổi nguyên tử: đích trở thành embedding hiện tại. */
    public void completeReembed() {
        switchEmbedding(pendingEmbeddingConnectionId, pendingEmbeddingModel, pendingEmbeddingDimensions);
    }

    public void failReembed(String error) {
        this.reembedStatus = ReembedStatus.FAILED;
        this.reembedError = error;
        this.reembedUpdatedAt = Instant.now();
        this.updatedAt = reembedUpdatedAt;
    }

    /** Huỷ / sau hoán đổi: về trạng thái không có đích chờ. */
    public void clearReembed() {
        this.pendingEmbeddingConnectionId = null;
        this.pendingEmbeddingModel = null;
        this.pendingEmbeddingDimensions = null;
        this.reembedId = null;
        this.reembedStatus = null;
        this.reembedDone = 0;
        this.reembedTotal = 0;
        this.reembedError = null;
        this.reembedStartedAt = null;
        this.reembedUpdatedAt = null;
        this.updatedAt = Instant.now();
    }

    public UUID getReembedId() {
        return reembedId;
    }

    public ReembedStatus getReembedStatus() {
        return reembedStatus;
    }

    public int getReembedDone() {
        return reembedDone;
    }

    public int getReembedTotal() {
        return reembedTotal;
    }

    public String getReembedError() {
        return reembedError;
    }

    public Instant getReembedStartedAt() {
        return reembedStartedAt;
    }

    public Instant getReembedUpdatedAt() {
        return reembedUpdatedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public UUID getEmbeddingConnectionId() {
        return embeddingConnectionId;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public int getEmbeddingDimensions() {
        return embeddingDimensions;
    }

    public int getChunkSize() {
        return chunkSize;
    }

    public int getChunkOverlap() {
        return chunkOverlap;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}

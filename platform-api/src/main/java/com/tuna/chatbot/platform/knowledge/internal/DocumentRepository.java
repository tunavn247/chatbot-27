package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.knowledge.domain.Document;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface DocumentRepository extends JpaRepository<Document, UUID> {

    List<Document> findByWorkspaceIdAndKnowledgeBaseIdOrderByCreatedAtDesc(UUID workspaceId, UUID knowledgeBaseId);

    List<Document> findByKnowledgeBaseId(UUID knowledgeBaseId);

    List<Document> findByWorkspaceIdAndKnowledgeBaseId(UUID workspaceId, UUID knowledgeBaseId);

    List<Document> findByWorkspaceId(UUID workspaceId);

    Optional<Document> findByIdAndWorkspaceId(UUID id, UUID workspaceId);

    boolean existsByKnowledgeBaseIdAndSha256(UUID knowledgeBaseId, String sha256);

    /** CF-23: đếm tài liệu theo trạng thái (đổi embedding cần không còn QUEUED/PROCESSING; tổng = số READY). */
    long countByKnowledgeBaseIdAndStatusIn(UUID knowledgeBaseId, Collection<Document.Status> statuses);

    /** Tài liệu kẹt ở QUEUED (vd. Redis lỗi sau commit) — được đưa lại vào hàng đợi định kỳ. */
    List<Document> findByStatusAndUpdatedAtBefore(Document.Status status, Instant before, Limit limit);

    /**
     * Đưa tài liệu PROCESSING quá hạn về QUEUED — có điều kiện, để không ghi đè kết quả engine vừa báo về
     * (READY/FAILED) giữa lúc đọc và ghi. Trả 1 nếu đã chuyển.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Document d set d.status = com.tuna.chatbot.platform.knowledge.domain.Document.Status.QUEUED,"
            + " d.error = null, d.updatedAt = :now"
            + " where d.id = :id and d.status = com.tuna.chatbot.platform.knowledge.domain.Document.Status.PROCESSING"
            + " and d.updatedAt < :before")
    int requeueIfStalled(UUID id, Instant before, Instant now);

    @Query("select d.knowledgeBaseId, d.status, count(d) from Document d where d.workspaceId = :workspaceId"
            + " group by d.knowledgeBaseId, d.status")
    List<Object[]> countByKnowledgeBaseAndStatus(UUID workspaceId);

    /** CF-24: loại văn bản đang dùng trong kho. */
    @Query("select distinct d.docType from Document d where d.workspaceId = :workspaceId"
            + " and d.knowledgeBaseId = :knowledgeBaseId and d.docType is not null")
    List<String> distinctDocTypes(UUID workspaceId, UUID knowledgeBaseId);

    /** CF-24: tag đang dùng trong kho (đã chuẩn hoá lowercase khi ghi). */
    @Query(
            value = "select distinct t from documents d cross join unnest(d.tags) as t"
                    + " where d.workspace_id = :workspaceId and d.knowledge_base_id = :knowledgeBaseId order by t",
            nativeQuery = true)
    List<String> distinctTags(UUID workspaceId, UUID knowledgeBaseId);
}

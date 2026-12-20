package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface KnowledgeBaseRepository extends JpaRepository<KnowledgeBase, UUID> {

    List<KnowledgeBase> findByWorkspaceIdOrderByCreatedAtAsc(UUID workspaceId);

    Optional<KnowledgeBase> findByIdAndWorkspaceId(UUID id, UUID workspaceId);

    List<KnowledgeBase> findByWorkspaceIdAndIdIn(UUID workspaceId, Collection<UUID> ids);

    // ------------------------------------------------------------------ CF-23: khoá hàng khi đổi embedding

    /** {@code FOR UPDATE}: mọi thay đổi trạng thái nhúng lại (bắt đầu/tiến độ/hoàn tất/lỗi/huỷ) và xoá kho. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select kb from KnowledgeBase kb where kb.id = :id and kb.workspaceId = :workspaceId")
    Optional<KnowledgeBase> findForUpdate(UUID id, UUID workspaceId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select kb from KnowledgeBase kb where kb.id = :id")
    Optional<KnowledgeBase> findForUpdate(UUID id);

    /**
     * {@code FOR SHARE}: thao tác nội dung (tải lên/xoá/lập chỉ mục lại, engine báo PROCESSING) kiểm tra "không đang
     * nhúng lại" — tuần tự hoá với lúc bắt đầu nhúng lại (đếm tài liệu QUEUED/PROCESSING).
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select kb from KnowledgeBase kb where kb.id = :id and kb.workspaceId = :workspaceId")
    Optional<KnowledgeBase> findForShare(UUID id, UUID workspaceId);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select kb from KnowledgeBase kb where kb.id = :id")
    Optional<KnowledgeBase> findForShare(UUID id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select kb from KnowledgeBase kb where kb.workspaceId = :workspaceId")
    List<KnowledgeBase> findForShareByWorkspaceId(UUID workspaceId);

    /** Lần nhúng lại RUNNING không có tiến độ từ trước {@code before} — job có thể đã thất lạc. */
    List<KnowledgeBase> findByReembedStatusAndReembedUpdatedAtBefore(
            KnowledgeBase.ReembedStatus status, Instant before, Limit limit);

    /**
     * Đánh dấu đã đẩy lại lần nhúng lại bị kẹt — có điều kiện (vẫn cùng lần chạy, vẫn RUNNING, vẫn quá hạn) để không đè
     * kết quả engine vừa báo. Trả 1 nếu đã cập nhật.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update KnowledgeBase kb set kb.reembedUpdatedAt = :now where kb.id = :id and kb.reembedId = :reembedId"
            + " and kb.reembedStatus = com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase.ReembedStatus.RUNNING"
            + " and kb.reembedUpdatedAt < :before")
    int touchStalledReembed(UUID id, UUID reembedId, Instant before, Instant now);
}

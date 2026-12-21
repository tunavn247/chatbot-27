package com.tuna.chatbot.platform.conversation.internal;

import com.tuna.chatbot.platform.conversation.domain.Conversation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ConversationRepository extends JpaRepository<Conversation, UUID> {

    Optional<Conversation> findByIdAndWorkspaceIdAndUserId(UUID id, UUID workspaceId, UUID userId);

    Optional<Conversation> findByIdAndWorkspaceIdAndApiKeyId(UUID id, UUID workspaceId, UUID apiKeyId);

    Optional<Conversation> findByIdAndWorkspaceIdAndWidgetVisitorId(UUID id, UUID workspaceId, UUID widgetVisitorId);

    List<Conversation> findByWorkspaceIdAndUserIdOrderByUpdatedAtDesc(UUID workspaceId, UUID userId, Limit limit);

    List<Conversation> findByWorkspaceIdAndUserIdAndAssistantIdOrderByUpdatedAtDesc(
            UUID workspaceId, UUID userId, UUID assistantId, Limit limit);

    /**
     * CF-14: hội thoại của user có tiêu đề hoặc nội dung tin nhắn khớp {@code pattern} (LIKE, không phân biệt hoa
     * thường). {@code pattern} đã escape {@code % _ \} — ký tự escape là {@code \}. {@code assistantId} null = mọi trợ lý.
     */
    @Query("""
            select c from Conversation c
            where c.workspaceId = :workspaceId and c.userId = :userId
              and (:assistantId is null or c.assistantId = :assistantId)
              and (lower(c.title) like lower(:pattern) escape '\\'
                   or exists (select 1 from Message m
                              where m.conversationId = c.id and lower(m.content) like lower(:pattern) escape '\\'))
            order by c.updatedAt desc
            """)
    List<Conversation> search(UUID workspaceId, UUID userId, UUID assistantId, String pattern, Limit limit);

    /** Chỉ đổi khi tiêu đề vẫn là bản mặc định — không ghi đè tiêu đề người dùng đã đặt. */
    @Modifying
    @Query("update Conversation c set c.title = :title where c.id = :id and c.title = :expected")
    int replaceTitle(UUID id, String expected, String title);

    /**
     * CF-14: người dùng đổi tên. Chỉ ghi cột {@code title} (không ghi đè {@code updatedAt} của lượt chat đang chạy song
     * song) và không điều kiện — luôn thắng {@link #replaceTitle}: nếu tiêu đề LLM ghi trước thì bị ghi đè, nếu đổi tên
     * ghi trước thì điều kiện {@code title = expected} của tiêu đề LLM không còn khớp.
     */
    @Modifying
    @Query("update Conversation c set c.title = :title where c.id = :id")
    int rename(UUID id, String title);
}

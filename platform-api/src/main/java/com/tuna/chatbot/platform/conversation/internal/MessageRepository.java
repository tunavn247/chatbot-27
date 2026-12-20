package com.tuna.chatbot.platform.conversation.internal;

import com.tuna.chatbot.platform.conversation.domain.Message;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MessageRepository extends JpaRepository<Message, UUID> {

    List<Message> findByConversationIdOrderByCreatedAtAsc(UUID conversationId);

    /** N tin gần nhất (giảm dần) — service đảo lại thành thứ tự thời gian. */
    List<Message> findByConversationIdOrderByCreatedAtDesc(UUID conversationId, Limit limit);

    Optional<Message> findByIdAndWorkspaceId(UUID id, UUID workspaceId);
}

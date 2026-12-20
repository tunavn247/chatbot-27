package com.tuna.chatbot.platform.conversation.internal;

import com.tuna.chatbot.platform.conversation.domain.MessageFeedback;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface MessageFeedbackRepository extends JpaRepository<MessageFeedback, MessageFeedback.Key> {

    @Query("select f from MessageFeedback f where f.id.userId = :userId and f.id.messageId in :messageIds")
    List<MessageFeedback> findForMessages(UUID userId, Collection<UUID> messageIds);
}

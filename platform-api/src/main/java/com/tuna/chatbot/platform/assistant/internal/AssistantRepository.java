package com.tuna.chatbot.platform.assistant.internal;

import com.tuna.chatbot.platform.assistant.domain.Assistant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AssistantRepository extends JpaRepository<Assistant, UUID> {

    List<Assistant> findByWorkspaceIdOrderByCreatedAtAsc(UUID workspaceId);

    Optional<Assistant> findByIdAndWorkspaceId(UUID id, UUID workspaceId);
}

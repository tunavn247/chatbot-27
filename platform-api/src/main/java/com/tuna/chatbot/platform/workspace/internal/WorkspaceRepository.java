package com.tuna.chatbot.platform.workspace.internal;

import com.tuna.chatbot.platform.workspace.domain.Workspace;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WorkspaceRepository extends JpaRepository<Workspace, UUID> {}

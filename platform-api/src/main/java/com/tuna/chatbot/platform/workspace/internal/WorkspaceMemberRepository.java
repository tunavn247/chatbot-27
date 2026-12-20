package com.tuna.chatbot.platform.workspace.internal;

import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, WorkspaceMember.Key> {

    @Query("select m from WorkspaceMember m where m.id.userId = :userId order by m.createdAt asc")
    List<WorkspaceMember> findByUserId(UUID userId);

    @Query("select m from WorkspaceMember m where m.id.workspaceId = :workspaceId order by m.createdAt asc")
    List<WorkspaceMember> findByWorkspaceId(UUID workspaceId);
}

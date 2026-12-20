package com.tuna.chatbot.platform.team.internal;

import com.tuna.chatbot.platform.team.domain.Invitation;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface InvitationRepository extends JpaRepository<Invitation, UUID> {

    Optional<Invitation> findByTokenHash(String tokenHash);

    Optional<Invitation> findByIdAndWorkspaceId(UUID id, UUID workspaceId);

    List<Invitation> findTop100ByWorkspaceIdOrderByCreatedAtDesc(UUID workspaceId);

    /** Lời mời chưa chấp nhận / chưa thu hồi (kể cả đã hết hạn) của một email trong workspace. */
    @Query("select i from Invitation i where i.workspaceId = :workspaceId and lower(i.email) = lower(:email)"
            + " and i.acceptedAt is null and i.revokedAt is null")
    List<Invitation> findOpen(UUID workspaceId, String email);
}

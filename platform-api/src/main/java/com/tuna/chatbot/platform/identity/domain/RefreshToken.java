package com.tuna.chatbot.platform.identity.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Refresh token: chỉ lưu SHA-256. Rotation theo family — tái sử dụng token đã thu hồi ⇒ thu hồi cả family. */
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {

    @Id
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "token_hash", nullable = false, unique = true)
    private String tokenHash;

    @Column(name = "family_id", nullable = false)
    private UUID familyId;

    /** Workspace của phiên (CF-01); null = token cũ → workspace mặc định. */
    @Column(name = "workspace_id")
    private UUID workspaceId;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected RefreshToken() {}

    public RefreshToken(UUID userId, UUID workspaceId, String tokenHash, UUID familyId, Instant expiresAt) {
        this.id = Ids.newId();
        this.userId = userId;
        this.workspaceId = workspaceId;
        this.tokenHash = tokenHash;
        this.familyId = familyId;
        this.expiresAt = expiresAt;
        this.createdAt = Instant.now();
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    public boolean isExpired(Instant now) {
        return now.isAfter(expiresAt);
    }

    public boolean revokedWithin(Duration grace, Instant now) {
        return revokedAt != null && !revokedAt.plus(grace).isBefore(now);
    }

    public void revoke() {
        if (revokedAt == null) {
            revokedAt = Instant.now();
        }
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public UUID getFamilyId() {
        return familyId;
    }
}

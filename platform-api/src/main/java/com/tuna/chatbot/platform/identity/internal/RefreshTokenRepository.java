package com.tuna.chatbot.platform.identity.internal;

import com.tuna.chatbot.platform.identity.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    boolean existsByFamilyIdAndRevokedAtIsNull(UUID familyId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :now where t.familyId = :familyId and t.revokedAt is null")
    int revokeFamily(UUID familyId, Instant now);

    /** CF-01: bị xoá khỏi / đổi vai trò trong workspace → mọi phiên của user ở workspace đó phải đăng nhập lại. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :now"
            + " where t.userId = :userId and t.workspaceId = :workspaceId and t.revokedAt is null")
    int revokeForWorkspace(UUID userId, UUID workspaceId, Instant now);

    /** CF-03: đổi / đặt lại mật khẩu → đăng xuất mọi thiết bị. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :now where t.userId = :userId and t.revokedAt is null")
    int revokeAllForUser(UUID userId, Instant now);
}

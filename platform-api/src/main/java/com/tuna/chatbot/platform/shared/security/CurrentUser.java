package com.tuna.chatbot.platform.shared.security;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Người dùng hiện tại, lấy từ JWT. {@code workspaceId} LUÔN đến từ token — không bao giờ từ request body/path.
 */
public record CurrentUser(UUID userId, UUID workspaceId, String role) {

    /** OWNER hoặc ADMIN (CF-02). */
    public boolean isAdmin() {
        return Roles.isAdmin(role);
    }

    public static CurrentUser from(Jwt jwt) {
        return new CurrentUser(
                UUID.fromString(jwt.getSubject()),
                UUID.fromString(jwt.getClaimAsString(JwtTokenService.CLAIM_WORKSPACE)),
                jwt.getClaimAsString(JwtTokenService.CLAIM_ROLE));
    }
}

package com.tuna.chatbot.platform.shared.security;

import java.security.Principal;
import java.util.UUID;

/**
 * CF-60: chủ thể của request {@code /api/public/**} đã xác thực bằng khoá API. Chỉ được chat với {@code assistantId}
 * trong {@code workspaceId}. {@link #getName()} = {@code apikey:<id>} (khoá rate limit).
 */
public record ApiKeyPrincipal(UUID keyId, UUID workspaceId, UUID assistantId) implements Principal {

    @Override
    public String getName() {
        return "apikey:" + keyId;
    }
}

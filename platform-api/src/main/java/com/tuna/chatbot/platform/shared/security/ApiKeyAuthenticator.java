package com.tuna.chatbot.platform.shared.security;

import java.util.Optional;

/**
 * CF-60 (SPI): kiểm tra khoá API dạng rõ. Module {@code apikey} cài đặt — {@code shared} không phụ thuộc ngược vào nó.
 * Khoá sai định dạng, không tồn tại hoặc đã thu hồi ⇒ {@link Optional#empty()}.
 */
public interface ApiKeyAuthenticator {

    Optional<ApiKeyPrincipal> authenticate(String rawKey);
}

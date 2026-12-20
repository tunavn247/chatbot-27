package com.tuna.chatbot.platform.identity.api;

import com.tuna.chatbot.platform.shared.security.JwtKeys;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * CF-44: khoá công khai để service khác tự xác minh access token (RS256, chọn theo {@code kid}). Gồm khoá đang ký và khoá
 * cũ còn trong {@code JWT_PREVIOUS_PUBLIC_KEYS}. Công khai, cache ngắn để xoay khoá lan nhanh.
 */
@Tag(name = "auth")
@RestController
public class JwksController {

    private final JwtKeys keys;

    public JwksController(JwtKeys keys) {
        this.keys = keys;
    }

    @Operation(summary = "JWKS — khoá công khai xác minh access token")
    @GetMapping("/api/v1/auth/jwks")
    public ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(keys.publicJwks());
    }
}

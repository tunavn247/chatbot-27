package com.tuna.chatbot.platform.shared.security;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/** Phát access token ngắn hạn, ký RS256 với {@code kid} của khoá đang dùng (CF-44) — xác minh được qua JWKS. */
@Component
public class JwtTokenService {

    public static final String ISSUER = "tuna-platform-api";
    public static final String CLAIM_WORKSPACE = "wid";
    public static final String CLAIM_ROLE = "role";

    private final JwtEncoder encoder;
    private final AppProperties properties;
    private final JwtKeys keys;

    public JwtTokenService(JwtEncoder encoder, AppProperties properties, JwtKeys keys) {
        this.encoder = encoder;
        this.properties = properties;
        this.keys = keys;
    }

    public record AccessToken(String value, long expiresInSeconds) {}

    public AccessToken issue(UUID userId, UUID workspaceId, String role, String email) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.jwt().accessTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(userId.toString())
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim(CLAIM_WORKSPACE, workspaceId.toString())
                .claim(CLAIM_ROLE, role)
                .claim("email", email)
                .build();
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256)
                .keyId(keys.currentKeyId())
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new AccessToken(token, properties.jwt().accessTtl().toSeconds());
    }
}

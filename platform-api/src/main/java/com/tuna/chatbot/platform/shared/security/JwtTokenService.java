package com.tuna.chatbot.platform.shared.security;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.time.Instant;
import java.util.UUID;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/** Phát access token ngắn hạn (HS256). M4: chuyển RS256 + JWKS (CF-44). */
@Component
public class JwtTokenService {

    public static final String ISSUER = "tuna-platform-api";
    public static final String CLAIM_WORKSPACE = "wid";
    public static final String CLAIM_ROLE = "role";

    private final JwtEncoder encoder;
    private final AppProperties properties;

    public JwtTokenService(JwtEncoder encoder, AppProperties properties) {
        this.encoder = encoder;
        this.properties = properties;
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
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new AccessToken(token, properties.jwt().accessTtl().toSeconds());
    }
}

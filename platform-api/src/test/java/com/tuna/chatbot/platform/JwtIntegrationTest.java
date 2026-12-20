package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** CF-44: access token RS256 có kid; JWKS công khai xác minh được token; token HS256 (trước CF-44) ⇒ 401. */
class JwtIntegrationTest extends IntegrationTestSupport {

    @Test
    void issuesRs256TokensVerifiableThroughThePublicJwks() throws Exception {
        Session session = register("jwt-" + UUID.randomUUID() + "@example.com");
        SignedJWT token = SignedJWT.parse(session.token());
        assertThat(token.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.RS256);
        assertThat(token.getHeader().getKeyID()).isNotBlank();

        String body = mvc.perform(get("/api/v1/auth/jwks"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=300, public"))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("\"d\"");
        JWKSet jwks = JWKSet.parse(body);
        RSAKey key = (RSAKey) jwks.getKeyByKeyId(token.getHeader().getKeyID());
        assertThat(key).as("kid của token có trong JWKS").isNotNull();
        assertThat(key.isPrivate()).isFalse();
        assertThat(token.verify(new RSASSAVerifier(key))).isTrue();
        assertThat(token.getJWTClaimsSet().getIssuer()).isEqualTo(JwtTokenService.ISSUER);
        assertThat(token.getJWTClaimsSet().getSubject()).isNotBlank();

        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + session.token()))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsLegacyHs256Tokens() throws Exception {
        Session session = register("jwt-legacy-" + UUID.randomUUID() + "@example.com");
        JWTClaimsSet claims = SignedJWT.parse(session.token()).getJWTClaimsSet();
        SignedJWT legacy = new SignedJWT(
                new JWSHeader(JWSAlgorithm.HS256),
                new JWTClaimsSet.Builder(claims)
                        .expirationTime(Date.from(Instant.now().plusSeconds(600)))
                        .build());
        legacy.sign(new MACSigner("test-jwt-secret-0123456789abcdef0123456789".getBytes(StandardCharsets.UTF_8)));
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + legacy.serialize()))
                .andExpect(status().isUnauthorized());
    }
}

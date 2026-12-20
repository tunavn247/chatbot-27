package com.tuna.chatbot.platform.shared.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;

/** CF-44: nạp khoá RSA (PEM / base64 DER / base64 của PEM), kid, JWKS chỉ công khai, xoay khoá, từ chối token lạ. */
class JwtKeysTest {

    private static final Base64.Encoder B64 = Base64.getEncoder();

    @Test
    void loadsTheSameKeyFromPemBase64DerAndBase64PemWithAStableKid() throws Exception {
        KeyPair pair = rsa(2048);
        byte[] der = pair.getPrivate().getEncoded();
        String pem = "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder().encodeToString(der)
                + "\n-----END PRIVATE KEY-----\n";

        String kid = keys(pem, List.of()).currentKeyId();
        assertThat(keys(B64.encodeToString(der), List.of()).currentKeyId()).isEqualTo(kid);
        assertThat(keys(B64.encodeToString(pem.getBytes(StandardCharsets.US_ASCII)), List.of())
                        .currentKeyId())
                .isEqualTo(kid);
        assertThat(kid).matches("[A-Za-z0-9_-]{43}");

        // PKCS#1 (openssl genpkey -outform DER, "BEGIN RSA PRIVATE KEY") ⇒ cùng khoá.
        byte[] pkcs1 = pkcs1Of(der);
        assertThat(JwtKeys.isPkcs1(pkcs1)).isTrue();
        assertThat(JwtKeys.isPkcs1(der)).isFalse();
        assertThat(keys(B64.encodeToString(pkcs1), List.of()).currentKeyId()).isEqualTo(kid);
        String rsaPem = "-----BEGIN RSA PRIVATE KEY-----\n"
                + Base64.getMimeEncoder().encodeToString(pkcs1) + "\n-----END RSA PRIVATE KEY-----\n";
        assertThat(keys(rsaPem, List.of()).currentKeyId()).isEqualTo(kid);
    }

    /** Lấy RSAPrivateKey (PKCS#1) ra khỏi PrivateKeyInfo: OCTET STRING cuối cùng của PKCS#8. */
    private static byte[] pkcs1Of(byte[] pkcs8) {
        int i = 0;
        while (!(pkcs8[i] == 0x04 && (pkcs8[i + 1] & 0xff) == 0x82)) {
            i++;
        }
        int length = ((pkcs8[i + 2] & 0xff) << 8) | (pkcs8[i + 3] & 0xff);
        return java.util.Arrays.copyOfRange(pkcs8, i + 4, i + 4 + length);
    }

    @Test
    void publishesOnlyPublicPartsIncludingPreviousKeys() throws Exception {
        KeyPair current = rsa(2048);
        KeyPair previous = rsa(2048);
        JwtKeys keys = keys(
                B64.encodeToString(current.getPrivate().getEncoded()),
                List.of(B64.encodeToString(previous.getPublic().getEncoded())));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> published =
                (List<Map<String, Object>>) keys.publicJwks().get("keys");
        assertThat(published).hasSize(2);
        assertThat(published.get(0).get("kid")).isEqualTo(keys.currentKeyId());
        for (Map<String, Object> jwk : published) {
            assertThat(jwk)
                    .containsEntry("kty", "RSA")
                    .containsEntry("alg", "RS256")
                    .containsEntry("use", "sig");
            assertThat(jwk).doesNotContainKeys("d", "p", "q", "dp", "dq", "qi");
        }
    }

    @Test
    void verifiesTokensFromTheCurrentAndPreviousKeyAndRejectsEverythingElse() throws Exception {
        KeyPair previous = rsa(2048);
        JwtKeys old = keys(B64.encodeToString(previous.getPrivate().getEncoded()), List.of());
        JwtKeys rotated = keys(
                B64.encodeToString(rsa(2048).getPrivate().getEncoded()),
                List.of(B64.encodeToString(previous.getPublic().getEncoded())));
        var decoder = rotated.decoder();

        assertThat(decoder.decode(issue(rotated)).getSubject()).isEqualTo("user-1");
        assertThat(decoder.decode(issue(old)).getSubject())
                .as("token ký bằng khoá cũ còn hạn")
                .isEqualTo("user-1");

        // Sau khi bỏ khoá cũ khỏi danh sách ⇒ token cũ hết hiệu lực.
        JwtKeys dropped = keys(B64.encodeToString(rsa(2048).getPrivate().getEncoded()), List.of());
        assertThatThrownBy(() -> dropped.decoder().decode(issue(old))).isInstanceOf(JwtException.class);

        // HS256 (kiểu token trước CF-44), alg=none, RSA lạ dùng lại kid ⇒ từ chối.
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(JwtTokenService.ISSUER)
                .subject("user-1")
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .build();
        SignedJWT hmac = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        hmac.sign(new MACSigner("test-jwt-secret-0123456789abcdef0123456789".getBytes(StandardCharsets.UTF_8)));
        assertThatThrownBy(() -> decoder.decode(hmac.serialize())).isInstanceOf(JwtException.class);
        assertThatThrownBy(() -> decoder.decode(new PlainJWT(claims).serialize()))
                .isInstanceOf(JwtException.class);
        SignedJWT forged = new SignedJWT(
                new JWSHeader.Builder(JWSAlgorithm.RS256)
                        .keyID(rotated.currentKeyId())
                        .build(),
                claims);
        forged.sign(new RSASSASigner(rsa(2048).getPrivate()));
        assertThatThrownBy(() -> decoder.decode(forged.serialize())).isInstanceOf(JwtException.class);

        // Sai issuer ⇒ từ chối dù chữ ký đúng.
        String foreign = rotated.encoder()
                .encode(JwtEncoderParameters.from(
                        JwsHeader.with(SignatureAlgorithm.RS256)
                                .keyId(rotated.currentKeyId())
                                .build(),
                        JwtClaimsSet.builder()
                                .issuer("someone-else")
                                .subject("user-1")
                                .expiresAt(Instant.now().plusSeconds(60))
                                .build()))
                .getTokenValue();
        assertThatThrownBy(() -> decoder.decode(foreign)).isInstanceOf(JwtException.class);
    }

    @Test
    void requiresAStrongKeyUnlessEphemeralKeysAreAllowed() throws Exception {
        assertThatThrownBy(() -> JwtKeys.from(config(null, List.of(), false)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_PRIVATE_KEY");
        assertThat(JwtKeys.from(config(" ", List.of(), true)).currentKeyId()).isNotBlank();
        assertThatThrownBy(() -> keys(B64.encodeToString(rsa(1024).getPrivate().getEncoded()), List.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("Khoá RSA phải ≥ 2048 bit");
        assertThatThrownBy(() -> keys("not-a-key", List.of())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> keys(B64.encodeToString(rsa(2048).getPrivate().getEncoded()), List.of("bm9wZQ==")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_PREVIOUS_PUBLIC_KEYS");
    }

    private static String issue(JwtKeys keys) {
        return keys.encoder()
                .encode(JwtEncoderParameters.from(
                        JwsHeader.with(SignatureAlgorithm.RS256)
                                .keyId(keys.currentKeyId())
                                .build(),
                        JwtClaimsSet.builder()
                                .issuer(JwtTokenService.ISSUER)
                                .subject("user-1")
                                .issuedAt(Instant.now())
                                .expiresAt(Instant.now().plus(Duration.ofMinutes(5)))
                                .build()))
                .getTokenValue();
    }

    private static JwtKeys keys(String privateKey, List<String> previous) {
        return JwtKeys.from(config(privateKey, previous, false));
    }

    private static AppProperties.Jwt config(String privateKey, List<String> previous, boolean ephemeral) {
        return new AppProperties.Jwt(
                privateKey, previous, ephemeral, Duration.ofMinutes(15), Duration.ofDays(14), null);
    }

    private static KeyPair rsa(int bits) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(bits);
        return generator.generateKeyPair();
    }
}

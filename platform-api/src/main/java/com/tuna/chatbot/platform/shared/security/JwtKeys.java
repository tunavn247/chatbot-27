package com.tuna.chatbot.platform.shared.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * CF-44: khoá ký access token (RS256) + khoá công khai cũ còn xác minh. {@code kid} = JWK thumbprint SHA-256 (RFC
 * 7638) — ổn định theo khoá, không phải cấu hình riêng.
 */
public final class JwtKeys {

    static final int MIN_BITS = 2048;
    private static final Logger log = LoggerFactory.getLogger(JwtKeys.class);

    private final RSAKey signing;
    private final List<RSAKey> verification;

    JwtKeys(RSAKey signing, List<RSAKey> previous) {
        this.signing = signing;
        Map<String, RSAKey> byKid = new LinkedHashMap<>();
        byKid.put(signing.getKeyID(), signing.toPublicJWK());
        for (RSAKey key : previous) {
            byKid.putIfAbsent(key.getKeyID(), key);
        }
        this.verification = List.copyOf(byKid.values());
    }

    public static JwtKeys from(AppProperties.Jwt config) {
        RSAKey signing;
        if (config.privateKey() == null || config.privateKey().isBlank()) {
            if (!config.ephemeralKeyAllowed()) {
                throw new IllegalStateException("Thiếu JWT_PRIVATE_KEY (RSA PKCS#8, ≥ " + MIN_BITS
                        + " bit) — sinh bằng chatbot-infra/scripts/gen-secrets.sh");
            }
            log.warn("JWT_PRIVATE_KEY trống — dùng khoá RSA tạm sinh lúc khởi động: access token mất hiệu lực khi "
                    + "khởi động lại (client tự refresh). Chỉ dùng cho dev/CI.");
            signing = generate();
        } else {
            signing = signingKey(config.privateKey());
        }
        List<RSAKey> previous = new ArrayList<>();
        for (String encoded : config.previousPublicKeys()) {
            previous.add(publicKey(encoded));
        }
        return new JwtKeys(signing, previous);
    }

    /** Khoá đang ký (có phần riêng tư) — chỉ cho encoder. */
    RSAKey signing() {
        return signing;
    }

    public String currentKeyId() {
        return signing.getKeyID();
    }

    /** Khoá công khai dùng để xác minh: khoá đang ký trước, rồi khoá cũ. */
    public JWKSet verificationKeys() {
        return new JWKSet(new ArrayList<>(verification));
    }

    /** Encoder ký bằng khoá đang dùng (một khoá duy nhất trong nguồn ⇒ không mơ hồ). */
    public JwtEncoder encoder() {
        return new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(signing)));
    }

    /**
     * Chỉ chấp nhận RS256 với khoá trong JWKS của chính mình (chọn theo {@code kid}): token HS256 cũ, {@code alg=none},
     * khoá lạ ⇒ từ chối (client tự refresh). exp/nbf/iss do validator của Spring kiểm.
     */
    public JwtDecoder decoder() {
        DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
        processor.setJWSKeySelector(
                new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, new ImmutableJWKSet<>(verificationKeys())));
        processor.setJWTClaimsSetVerifier((claims, context) -> {});
        NimbusJwtDecoder decoder = new NimbusJwtDecoder(processor);
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(JwtTokenService.ISSUER));
        return decoder;
    }

    /** JWKS công bố — chỉ phần công khai. */
    public Map<String, Object> publicJwks() {
        return verificationKeys().toPublicJWKSet().toJSONObject(true);
    }

    static RSAKey generate() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(MIN_BITS);
            var pair = generator.generateKeyPair();
            return withKid(new RSAKey.Builder((RSAPublicKey) pair.getPublic()).privateKey(pair.getPrivate()));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    static RSAKey signingKey(String encoded) {
        try {
            var key = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8(encoded)));
            if (!(key instanceof RSAPrivateCrtKey crt)) {
                throw new IllegalStateException("JWT_PRIVATE_KEY phải là khoá RSA PKCS#8 đầy đủ (CRT)");
            }
            var publicKey = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent()));
            return withKid(new RSAKey.Builder(checkSize(publicKey)).privateKey(crt));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("JWT_PRIVATE_KEY không đọc được (cần RSA PKCS#8, PEM hoặc base64 DER)", e);
        }
    }

    static RSAKey publicKey(String encoded) {
        try {
            var key = (RSAPublicKey)
                    KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der(encoded, "PUBLIC KEY")));
            return withKid(new RSAKey.Builder(checkSize(key)));
        } catch (GeneralSecurityException | IllegalArgumentException | ClassCastException e) {
            throw new IllegalStateException("JWT_PREVIOUS_PUBLIC_KEYS có khoá không đọc được (cần RSA X.509)", e);
        }
    }

    /**
     * PKCS#8 DER của khoá riêng. Nhận cả PKCS#1 ({@code BEGIN RSA PRIVATE KEY}, hay {@code openssl genpkey -outform DER})
     * bằng cách bọc vào PrivateKeyInfo với AlgorithmIdentifier rsaEncryption.
     */
    static byte[] pkcs8(String encoded) {
        byte[] der = der(encoded, encoded.contains("RSA PRIVATE KEY") ? "RSA PRIVATE KEY" : "PRIVATE KEY");
        return isPkcs1(der) ? wrapPkcs1(der) : der;
    }

    /** PKCS#1 RSAPrivateKey: SEQUENCE { INTEGER 0, INTEGER n, … }; PKCS#8 thì sau version là SEQUENCE AlgorithmIdentifier. */
    static boolean isPkcs1(byte[] der) {
        if (der.length < 8 || der[0] != 0x30) {
            return false;
        }
        int offset = 1 + ((der[1] & 0x80) == 0 ? 1 : 1 + (der[1] & 0x7f));
        return offset + 3 < der.length
                && der[offset] == 0x02
                && der[offset + 1] == 0x01
                && der[offset + 2] == 0x00
                && der[offset + 3] == 0x02;
    }

    private static final byte[] RSA_ALGORITHM_IDENTIFIER = {
        0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00
    };

    private static byte[] wrapPkcs1(byte[] pkcs1) {
        byte[] octets = tlv(0x04, pkcs1);
        byte[] body = new byte[3 + RSA_ALGORITHM_IDENTIFIER.length + octets.length];
        body[0] = 0x02;
        body[1] = 0x01;
        body[2] = 0x00;
        System.arraycopy(RSA_ALGORITHM_IDENTIFIER, 0, body, 3, RSA_ALGORITHM_IDENTIFIER.length);
        System.arraycopy(octets, 0, body, 3 + RSA_ALGORITHM_IDENTIFIER.length, octets.length);
        return tlv(0x30, body);
    }

    /** DER tag-length-value (độ dài dạng ngắn hoặc dài tới 3 byte — đủ cho khoá RSA tới 16384 bit). */
    private static byte[] tlv(int tag, byte[] value) {
        int n = value.length;
        byte[] length = n < 0x80
                ? new byte[] {(byte) n}
                : n < 0x100
                        ? new byte[] {(byte) 0x81, (byte) n}
                        : n < 0x10000
                                ? new byte[] {(byte) 0x82, (byte) (n >> 8), (byte) n}
                                : new byte[] {(byte) 0x83, (byte) (n >> 16), (byte) (n >> 8), (byte) n};
        byte[] out = new byte[1 + length.length + n];
        out[0] = (byte) tag;
        System.arraycopy(length, 0, out, 1, length.length);
        System.arraycopy(value, 0, out, 1 + length.length, n);
        return out;
    }

    /** PEM (có/không header) hoặc base64 DER một dòng. */
    private static byte[] der(String encoded, String pemLabel) {
        String body = encoded.replace("-----BEGIN " + pemLabel + "-----", "")
                .replace("-----END " + pemLabel + "-----", "")
                .replaceAll("\\s+", "");
        byte[] decoded = Base64.getDecoder().decode(body);
        String text = new String(decoded, java.nio.charset.StandardCharsets.US_ASCII);
        // base64 của cả file PEM (cách dễ đặt PEM nhiều dòng vào biến môi trường)
        return text.startsWith("-----BEGIN ") ? der(text, pemLabel) : decoded;
    }

    private static RSAPublicKey checkSize(RSAPublicKey key) {
        if (key.getModulus().bitLength() < MIN_BITS) {
            throw new IllegalArgumentException("Khoá RSA phải ≥ " + MIN_BITS + " bit");
        }
        return key;
    }

    private static RSAKey withKid(RSAKey.Builder builder) {
        try {
            RSAKey draft = builder.keyUse(KeyUse.SIGNATURE)
                    .algorithm(JWSAlgorithm.RS256)
                    .build();
            return new RSAKey.Builder(draft)
                    .keyID(draft.computeThumbprint().toString())
                    .build();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}

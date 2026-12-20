package com.tuna.chatbot.platform.shared.config;

import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        Jwt jwt,
        @NotBlank String encryptionKey,
        List<String> encryptionPreviousKeys,
        Boolean encryptionReencryptOnStartup,
        @NotBlank String serviceToken,
        Engine engine,
        Storage storage,
        List<String> corsOrigins,
        boolean cookieSecure,
        String ingestionStream,
        String ingestionGroup,
        Duration ingestionProcessingTimeout,
        int chatHistoryMessages,
        RateLimit rateLimit) {

    public AppProperties {
        encryptionPreviousKeys = encryptionPreviousKeys == null
                ? List.of()
                : encryptionPreviousKeys.stream()
                        .filter(k -> k != null && !k.isBlank())
                        .toList();
        encryptionReencryptOnStartup = encryptionReencryptOnStartup == null || encryptionReencryptOnStartup;
        ingestionStream = ingestionStream == null || ingestionStream.isBlank() ? "ingestion:jobs" : ingestionStream;
        ingestionGroup = ingestionGroup == null || ingestionGroup.isBlank() ? "knowledge-engine" : ingestionGroup;
        ingestionProcessingTimeout =
                ingestionProcessingTimeout == null ? Duration.ofMinutes(30) : ingestionProcessingTimeout;
        rateLimit = rateLimit == null ? new RateLimit(true, null, null) : rateLimit;
    }

    /** {@code refreshReuseGrace}: cửa sổ cho phép dùng lại refresh token vừa xoay (nhiều tab refresh cùng lúc). */
    /**
     * CF-44: access token ký RS256.
     *
     * @param privateKey khoá ký RSA PKCS#8 — PEM hoặc base64 của DER (một dòng, hợp với biến môi trường)
     * @param previousPublicKeys khoá công khai cũ (X.509 SubjectPublicKeyInfo, PEM hoặc base64 DER) chỉ để xác minh
     *     token còn hạn sau khi xoay khoá; cũng được công bố ở JWKS
     * @param ephemeralKeyAllowed không có {@code privateKey} ⇒ sinh khoá tạm khi khởi động (dev/CI); production để
     *     {@code false} để thiếu khoá thì dừng ngay
     */
    public record Jwt(
            String privateKey,
            List<String> previousPublicKeys,
            boolean ephemeralKeyAllowed,
            Duration accessTtl,
            Duration refreshTtl,
            Duration refreshReuseGrace) {

        public Jwt {
            previousPublicKeys = previousPublicKeys == null
                    ? List.of()
                    : previousPublicKeys.stream()
                            .filter(k -> k != null && !k.isBlank())
                            .toList();
            refreshReuseGrace = refreshReuseGrace == null ? Duration.ofSeconds(10) : refreshReuseGrace;
        }
    }

    public record Engine(@NotBlank String baseUrl, Duration connectTimeout, Duration chatTimeout) {}

    /**
     * CF-22: {@code type} = {@code local} (mặc định) | {@code s3}. {@code localPath} luôn cần (tệp tạm khi upload;
     * với {@code local} còn là nơi lưu chính).
     */
    public record Storage(String type, @NotBlank String localPath, S3 s3) {

        public Storage {
            type = type == null || type.isBlank() ? "local" : type.strip().toLowerCase(java.util.Locale.ROOT);
            if (!type.equals("local") && !type.equals("s3")) {
                throw new IllegalArgumentException("app.storage.type phải là local hoặc s3");
            }
            if (type.equals("s3") && (s3 == null || s3.bucket() == null)) {
                throw new IllegalArgumentException("app.storage.s3.bucket bắt buộc khi app.storage.type=s3");
            }
        }
    }

    /**
     * {@code endpoint}: bỏ trống cho AWS; R2 {@code https://<account>.r2.cloudflarestorage.com}; MinIO
     * {@code http://minio:9000} + {@code pathStyle=true}. Không có access key → dùng default credentials chain (IAM role).
     */
    public record S3(
            String endpoint,
            String region,
            String bucket,
            String accessKey,
            String secretKey,
            boolean pathStyle,
            String prefix) {

        public S3 {
            endpoint = blankToNull(endpoint);
            region = blankToNull(region) == null ? "us-east-1" : region.strip();
            bucket = blankToNull(bucket);
            accessKey = blankToNull(accessKey);
            secretKey = blankToNull(secretKey);
            if ((accessKey == null) != (secretKey == null)) {
                throw new IllegalArgumentException("app.storage.s3: cần cả access-key và secret-key (hoặc bỏ cả hai)");
            }
            prefix = blankToNull(prefix) == null ? "" : prefix.strip().replaceAll("^/+|/+$", "") + "/";
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value.strip();
        }
    }

    /** CF-40: {@code auth} (login/register) theo IP, {@code chat} theo người dùng. */
    public record RateLimit(boolean enabled, Rule auth, Rule chat) {

        public RateLimit {
            auth = auth == null ? new Rule(30, Duration.ofMinutes(1)) : auth;
            chat = chat == null ? new Rule(20, Duration.ofMinutes(1)) : chat;
        }

        public record Rule(int limit, Duration window) {

            public Rule {
                if (limit < 1) {
                    throw new IllegalArgumentException("rate-limit limit phải ≥ 1");
                }
                window = window == null || window.isZero() || window.isNegative() ? Duration.ofMinutes(1) : window;
            }
        }
    }
}

package com.tuna.chatbot.platform.widget;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * CF-61: định dạng khoá công khai của widget ({@code tcbw_<24 [a-z0-9]>}, không bí mật), token khách ({@code
 * tcbv_<43 base64url = 256 bit>}, DB chỉ giữ SHA-256) và chuẩn hoá origin.
 */
final class WidgetFormat {

    static final String PUBLIC_KEY_SCHEME = "tcbw_";
    static final String VISITOR_SCHEME = "tcbv_";
    private static final int PUBLIC_KEY_LENGTH = 24;
    private static final int VISITOR_BYTES = 32;
    private static final String ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    static final Pattern PUBLIC_KEY = Pattern.compile("^tcbw_[a-z0-9]{24}$");
    private static final Pattern VISITOR_TOKEN = Pattern.compile("^tcbv_[A-Za-z0-9_-]{43}$");
    private static final Pattern HOST =
            Pattern.compile("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private WidgetFormat() {}

    static String newPublicKey() {
        StringBuilder key = new StringBuilder(PUBLIC_KEY_SCHEME);
        for (int i = 0; i < PUBLIC_KEY_LENGTH; i++) {
            key.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return key.toString();
    }

    static String newVisitorToken() {
        byte[] secret = new byte[VISITOR_BYTES];
        RANDOM.nextBytes(secret);
        return VISITOR_SCHEME + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
    }

    static boolean isPublicKey(String value) {
        return value != null && PUBLIC_KEY.matcher(value).matches();
    }

    /** Token đúng định dạng ⇒ băm; sai ⇒ rỗng (không chạm DB). */
    static Optional<String> visitorHash(String token) {
        return token != null && VISITOR_TOKEN.matcher(token).matches() ? Optional.of(hash(token)) : Optional.empty();
    }

    static String hash(String raw) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Origin chuẩn {@code scheme://host[:port]}: chỉ http/https, host thường hoá, bỏ cổng mặc định, không path / query /
     * userinfo / ký tự đại diện. Sai ⇒ rỗng. Dùng cho cả origin quản trị viên nhập lẫn header {@code Origin}.
     */
    static Optional<String> normalizeOrigin(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String trimmed = value.strip();
        if (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        try {
            URI uri = new URI(trimmed);
            String scheme = uri.getScheme() == null ? null : uri.getScheme().toLowerCase(Locale.ROOT);
            String host = uri.getHost() == null ? null : uri.getHost().toLowerCase(Locale.ROOT);
            if (!("http".equals(scheme) || "https".equals(scheme))
                    || host == null
                    || !HOST.matcher(host).matches()
                    || uri.getRawUserInfo() != null
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty())
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                return Optional.empty();
            }
            int port = uri.getPort();
            boolean defaultPort =
                    port == -1 || ("http".equals(scheme) && port == 80) || ("https".equals(scheme) && port == 443);
            return Optional.of(scheme + "://" + host + (defaultPort ? "" : ":" + port));
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }
}

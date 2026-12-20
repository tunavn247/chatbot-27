package com.tuna.chatbot.platform.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * CF-60: khoá {@code tcb_<prefix 12 [a-z0-9]>_<bí mật 43 ký tự base64url = 256 bit>}. DB chỉ lưu SHA-256 (hex) của cả
 * chuỗi — khoá đủ entropy nên không cần hàm băm chậm.
 */
final class ApiKeyFormat {

    static final String SCHEME = "tcb_";
    static final int PREFIX_LENGTH = 12;
    private static final int SECRET_BYTES = 32;
    private static final String PREFIX_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final Pattern KEY = Pattern.compile("^tcb_([a-z0-9]{12})_[A-Za-z0-9_-]{43}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Khoá vừa sinh: chuỗi đầy đủ (trả người dùng đúng một lần), prefix, băm. */
    record Generated(String raw, String prefix, String hash) {}

    private ApiKeyFormat() {}

    static Generated generate() {
        StringBuilder prefix = new StringBuilder(PREFIX_LENGTH);
        for (int i = 0; i < PREFIX_LENGTH; i++) {
            prefix.append(PREFIX_ALPHABET.charAt(RANDOM.nextInt(PREFIX_ALPHABET.length())));
        }
        byte[] secret = new byte[SECRET_BYTES];
        RANDOM.nextBytes(secret);
        String raw =
                SCHEME + prefix + "_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new Generated(raw, prefix.toString(), hash(raw));
    }

    /** Prefix của khoá đúng định dạng; sai định dạng ⇒ rỗng (không chạm DB). */
    static Optional<String> prefixOf(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        var matcher = KEY.matcher(raw);
        return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    static String hash(String raw) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** So khớp hằng thời gian. */
    static boolean matches(String raw, String storedHash) {
        return MessageDigest.isEqual(
                hash(raw).getBytes(StandardCharsets.US_ASCII), storedHash.getBytes(StandardCharsets.US_ASCII));
    }
}

package com.tuna.chatbot.platform.conversation;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.Locale;

/**
 * CF-14: tên tệp xuất hội thoại cho header {@code Content-Disposition}: {@code filename} ASCII an toàn (slug bỏ dấu
 * tiếng Việt) và — khi tiêu đề có ký tự ngoài ASCII — thêm {@code filename*} UTF-8 theo RFC 5987/6266.
 */
final class ExportFilenames {

    static final String FALLBACK_NAME = "hoi-thoai";
    private static final int MAX_SLUG_LENGTH = 60;
    private static final int MAX_NAME_CODE_POINTS = 100;
    private static final String ATTR_CHAR_SYMBOLS = "!#$&+-.^_`|~";

    private ExportFilenames() {}

    /** {@code attachment; filename="slug-ngày.ext"[; filename*=UTF-8''tiêu-đề-ngày.ext]}. */
    static String contentDisposition(String title, LocalDate date, String extension) {
        String suffix = "-" + date + "." + extension;
        String header = "attachment; filename=\"" + slug(title) + suffix + "\"";
        if (title.chars().allMatch(c -> c < 0x80)) {
            return header;
        }
        return header + "; filename*=UTF-8''" + encodeRfc5987(displayName(title) + suffix);
    }

    /** Chữ thường ASCII + chữ số nối bằng "-", bỏ dấu ("Nghỉ phép" → "nghi-phep"); rỗng → {@value #FALLBACK_NAME}. */
    static String slug(String title) {
        String ascii = Normalizer.normalize(title, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace('đ', 'd')
                .replace('Đ', 'D')
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-");
        String trimmed = trimDashes(ascii);
        if (trimmed.length() > MAX_SLUG_LENGTH) {
            trimmed = trimDashes(trimmed.substring(0, MAX_SLUG_LENGTH));
        }
        return trimmed.isEmpty() ? FALLBACK_NAME : trimmed;
    }

    /** Giữ nguyên tiếng Việt, chỉ thay ký tự cấm trong tên tệp (Windows/Unix) và ký tự điều khiển. */
    private static String displayName(String title) {
        String safe = title.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "-").strip();
        String cut = safe.codePoints()
                .limit(MAX_NAME_CODE_POINTS)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString()
                .strip();
        return cut.isEmpty() ? FALLBACK_NAME : cut;
    }

    /** Percent-encode UTF-8, giữ nguyên {@code attr-char} của RFC 5987. */
    static String encodeRfc5987(String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            int c = b & 0xFF;
            if ((c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || ATTR_CHAR_SYMBOLS.indexOf(c) >= 0) {
                out.write(c);
            } else {
                out.writeBytes(String.format("%%%02X", c).getBytes(StandardCharsets.US_ASCII));
            }
        }
        return out.toString(StandardCharsets.US_ASCII);
    }

    private static String trimDashes(String text) {
        return text.replaceAll("^-+|-+$", "");
    }
}

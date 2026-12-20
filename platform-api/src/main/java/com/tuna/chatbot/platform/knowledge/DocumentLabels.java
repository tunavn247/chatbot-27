package com.tuna.chatbot.platform.knowledge;

import com.tuna.chatbot.platform.shared.error.ApiException;
import java.text.Normalizer;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * CF-24: chuẩn hoá nhãn metadata tài liệu (loại văn bản, tag) — dùng chung cho metadata tài liệu và bộ lọc của trợ lý.
 * Engine chuẩn hoá lại y hệt (idempotent) trước khi ghi payload / lọc.
 *
 * <ul>
 *   <li>Chung: NFC → bỏ ký tự điều khiển → gộp khoảng trắng → trim; rỗng ⇒ không có.
 *   <li>Tag: thêm lowercase ({@link Locale#ROOT}), không chứa dấu phẩy (UI nhập cách nhau bằng dấu phẩy), bỏ trùng.
 *   <li>Loại văn bản: giữ cách viết hiển thị; so khớp không phân biệt hoa thường qua {@link #key(String)}.
 * </ul>
 */
public final class DocumentLabels {

    public static final int MAX_LENGTH = 50;
    public static final int MAX_ITEMS = 20;

    private DocumentLabels() {}

    /** Chuẩn hoá chung; {@code null} nếu rỗng. */
    static String clean(String value) {
        if (value == null) {
            return null;
        }
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFC)
                .replaceAll("\\p{Cntrl}", " ")
                .replaceAll("\\s+", " ")
                .strip();
        return normalized.isEmpty() ? null : normalized;
    }

    /** Khoá so khớp không phân biệt hoa thường (cũng là dạng engine lưu cho loại văn bản). */
    public static String key(String value) {
        String cleaned = clean(value);
        return cleaned == null ? null : cleaned.toLowerCase(Locale.ROOT);
    }

    /** Loại văn bản đã chuẩn hoá (giữ cách viết) hoặc {@code null}; quá dài ⇒ 400 {@code invalid_doc_type}. */
    public static String docType(String value) {
        String cleaned = clean(value);
        if (cleaned != null && cleaned.length() > MAX_LENGTH) {
            throw ApiException.badRequest(
                    "invalid_doc_type", "Loại văn bản tối đa " + MAX_LENGTH + " ký tự: \"" + cleaned + "\"");
        }
        return cleaned;
    }

    /** Danh sách tag đã chuẩn hoá, bỏ trùng, giữ thứ tự. */
    public static List<String> tags(Collection<String> values) {
        Map<String, String> out = new LinkedHashMap<>();
        if (values != null) {
            for (String value : values) {
                String tag = key(value);
                if (tag == null) {
                    continue;
                }
                if (tag.length() > MAX_LENGTH) {
                    throw ApiException.badRequest(
                            "invalid_tag", "Tag tối đa " + MAX_LENGTH + " ký tự: \"" + tag + "\"");
                }
                if (tag.contains(",")) {
                    throw ApiException.badRequest("invalid_tag", "Tag không được chứa dấu phẩy: \"" + tag + "\"");
                }
                out.putIfAbsent(tag, tag);
            }
        }
        if (out.size() > MAX_ITEMS) {
            throw ApiException.badRequest("too_many_tags", "Tối đa " + MAX_ITEMS + " tag");
        }
        return List.copyOf(out.values());
    }

    /** Danh sách loại văn bản (bộ lọc của trợ lý): bỏ trùng không phân biệt hoa thường, giữ cách viết đầu tiên. */
    public static List<String> docTypes(Collection<String> values) {
        Map<String, String> out = new LinkedHashMap<>();
        if (values != null) {
            for (String value : values) {
                String docType = docType(value);
                if (docType != null) {
                    out.putIfAbsent(docType.toLowerCase(Locale.ROOT), docType);
                }
            }
        }
        if (out.size() > MAX_ITEMS) {
            throw ApiException.badRequest("too_many_doc_types", "Tối đa " + MAX_ITEMS + " loại văn bản");
        }
        return List.copyOf(out.values());
    }
}

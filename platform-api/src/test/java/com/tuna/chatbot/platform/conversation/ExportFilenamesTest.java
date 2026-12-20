package com.tuna.chatbot.platform.conversation;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class ExportFilenamesTest {

    private static final LocalDate DATE = LocalDate.of(2026, 12, 6);

    @Test
    void slugStripsVietnameseDiacriticsAndPunctuation() {
        assertThat(ExportFilenames.slug("Đơn xin nghỉ phép — Quý IV/2026!")).isEqualTo("don-xin-nghi-phep-quy-iv-2026");
        assertThat(ExportFilenames.slug("  ***  ")).isEqualTo(ExportFilenames.FALLBACK_NAME);
        assertThat(ExportFilenames.slug("日本語")).isEqualTo(ExportFilenames.FALLBACK_NAME);
        assertThat(ExportFilenames.slug("a".repeat(59) + " bcd")).isEqualTo("a".repeat(59));
    }

    @Test
    void asciiTitleHasOnlyPlainFilename() {
        assertThat(ExportFilenames.contentDisposition("Leave policy", DATE, "md"))
                .isEqualTo("attachment; filename=\"leave-policy-2026-12-06.md\"");
    }

    @Test
    void nonAsciiTitleAddsRfc5987Filename() {
        assertThat(ExportFilenames.contentDisposition("Nghỉ phép: \"năm\"", DATE, "json"))
                .isEqualTo("attachment; filename=\"nghi-phep-nam-2026-12-06.json\"; "
                        + "filename*=UTF-8''Ngh%E1%BB%89%20ph%C3%A9p-%20-n%C4%83m--2026-12-06.json");
    }

    @Test
    void rfc5987KeepsAttrCharsAndEncodesTheRest() {
        assertThat(ExportFilenames.encodeRfc5987("a-Z_9.~ /%'")).isEqualTo("a-Z_9.~%20%2F%25%27");
    }
}

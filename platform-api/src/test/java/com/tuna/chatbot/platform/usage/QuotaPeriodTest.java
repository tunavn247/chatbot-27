package com.tuna.chatbot.platform.usage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class QuotaPeriodTest {

    @Test
    void periodIsTheUtcCalendarMonth() {
        QuotaPeriod p = QuotaPeriod.of(Instant.parse("2026-03-10T18:00:00Z"));
        assertThat(p.label()).isEqualTo("2026-03");
        assertThat(p.start()).isEqualTo(LocalDate.of(2026, 3, 1));
        assertThat(p.resetsAt()).isEqualTo(Instant.parse("2026-04-01T00:00:00Z"));
    }

    @Test
    void boundariesFollowUtcNotLocalTime() {
        // 23:59:59 UTC ngày cuối tháng (= 06:59 sáng ngày 1 giờ VN) vẫn thuộc tháng cũ.
        assertThat(QuotaPeriod.of(Instant.parse("2026-03-31T23:59:59Z")).label())
                .isEqualTo("2026-03");
        assertThat(QuotaPeriod.of(Instant.parse("2026-04-01T00:00:00Z")).label())
                .isEqualTo("2026-04");
    }

    @Test
    void decemberResetsInJanuaryOfTheNextYear() {
        QuotaPeriod december = QuotaPeriod.of(Instant.parse("2026-12-20T10:00:00Z"));
        assertThat(december.start()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(december.resetsAt()).isEqualTo(Instant.parse("2027-01-01T00:00:00Z"));
    }
}

package com.tuna.chatbot.platform.usage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tuna.chatbot.platform.shared.error.ApiException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class UsagePeriodTest {

    private static final Instant NOW = Instant.parse("2026-03-10T18:00:00Z"); // 2026-03-11 01:00 giờ VN

    @Test
    void defaultsToLast30DaysInTheGivenZone() {
        UsagePeriod utc = UsagePeriod.resolve(null, null, null, NOW);
        assertThat(utc.zone().getId()).isEqualTo("UTC");
        assertThat(utc.to()).isEqualTo(LocalDate.of(2026, 3, 10));
        assertThat(utc.from()).isEqualTo(LocalDate.of(2026, 2, 9));
        assertThat(utc.dates()).hasSize(30);

        UsagePeriod vn = UsagePeriod.resolve(null, null, " Asia/Ho_Chi_Minh ", NOW);
        assertThat(vn.to()).isEqualTo(LocalDate.of(2026, 3, 11)); // "hôm nay" theo múi giờ người dùng
    }

    @Test
    void boundariesAreLocalMidnights() {
        UsagePeriod p =
                UsagePeriod.resolve(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 2), "Asia/Ho_Chi_Minh", NOW);
        assertThat(p.start()).isEqualTo(Instant.parse("2026-02-28T17:00:00Z"));
        assertThat(p.endExclusive()).isEqualTo(Instant.parse("2026-03-02T17:00:00Z"));
    }

    @Test
    void daylightSavingDayIs23Hours() {
        // New York chuyển sang giờ mùa hè ngày 2026-03-08.
        UsagePeriod p =
                UsagePeriod.resolve(LocalDate.of(2026, 3, 8), LocalDate.of(2026, 3, 8), "America/New_York", NOW);
        assertThat(Duration.between(p.start(), p.endExclusive())).isEqualTo(Duration.ofHours(23));
    }

    @Test
    void rejectsInvalidRanges() {
        assertThatThrownBy(() -> UsagePeriod.resolve(LocalDate.of(2026, 3, 2), LocalDate.of(2026, 3, 1), null, NOW))
                .isInstanceOf(ApiException.class)
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("invalid_range");
        assertThat(UsagePeriod.resolve(LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31), null, NOW)
                        .dates())
                .hasSize(366);
        assertThatThrownBy(() -> UsagePeriod.resolve(LocalDate.of(2025, 1, 1), LocalDate.of(2026, 1, 2), null, NOW))
                .extracting(e -> ((ApiException) e).code())
                .isEqualTo("range_too_long");
    }

    @Test
    void acceptsOnlyIanaRegionIds() {
        for (String bad : new String[] {"Mars/Base", "+07:00", "GMT+7", "UTC+07:00", "Z"}) {
            assertThatThrownBy(() -> UsagePeriod.resolve(null, null, bad, NOW))
                    .as(bad)
                    .extracting(e -> ((ApiException) e).code())
                    .isEqualTo("invalid_time_zone");
        }
        assertThat(UsagePeriod.resolve(null, null, "Europe/Paris", NOW).zone().getId())
                .isEqualTo("Europe/Paris");
    }
}

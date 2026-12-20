package com.tuna.chatbot.platform.usage;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;

/**
 * CF-16: kỳ hạn mức = tháng dương lịch theo <b>UTC</b> (một chỗ quyết định múi giờ, giống {@code effectiveOn} của
 * CF-24). Với UTC+7, kỳ mới bắt đầu lúc 07:00 sáng ngày 1 giờ Việt Nam.
 */
public record QuotaPeriod(YearMonth month) {

    public static QuotaPeriod of(Instant instant) {
        return new QuotaPeriod(YearMonth.from(instant.atZone(ZoneOffset.UTC)));
    }

    /** Ngày 1 của tháng — khoá {@code usage_counters.period}. */
    public LocalDate start() {
        return month.atDay(1);
    }

    /** 00:00 UTC ngày 1 tháng sau. */
    public Instant resetsAt() {
        return month.plusMonths(1).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC);
    }

    /** {@code YYYY-MM}. */
    public String label() {
        return month.toString();
    }
}

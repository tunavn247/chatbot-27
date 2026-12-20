package com.tuna.chatbot.platform.usage;

import com.tuna.chatbot.platform.shared.error.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * CF-15: khoảng ngày {@code [from, to]} (bao gồm cả hai đầu) theo múi giờ {@code zone}. Ranh giới thực = 00:00 của
 * {@code from} → 00:00 của {@code to + 1} tại {@code zone} — đúng cả ngày đổi giờ (DST).
 */
public record UsagePeriod(LocalDate from, LocalDate to, ZoneId zone) {

    /** Tối đa một năm (kể cả năm nhuận). */
    public static final int MAX_DAYS = 366;

    /** Không truyền {@code from}: 30 ngày gần nhất tính tới {@code to}. */
    public static final int DEFAULT_DAYS = 30;

    private static final ZoneId UTC = ZoneId.of("UTC");

    /**
     * Chỉ nhận id vùng IANA (danh sách tzdb của JVM). Offset kiểu {@code +07:00}/{@code GMT+7} bị từ chối: Postgres
     * hiểu chuỗi offset theo quy ước POSIX (ngược dấu) khi dùng {@code AT TIME ZONE}.
     */
    private static final Set<String> REGION_IDS = ZoneId.getAvailableZoneIds();

    /**
     * @param from null → {@code to − 29 ngày}
     * @param to null → hôm nay theo {@code timeZone}
     * @param timeZone id IANA; null/rỗng → UTC
     */
    public static UsagePeriod resolve(LocalDate from, LocalDate to, String timeZone, Instant now) {
        ZoneId zone = zone(timeZone);
        LocalDate end = to != null ? to : LocalDate.ofInstant(now, zone);
        LocalDate start = from != null ? from : end.minusDays(DEFAULT_DAYS - 1L);
        if (start.isAfter(end)) {
            throw ApiException.badRequest("invalid_range", "Ngày bắt đầu phải trước hoặc bằng ngày kết thúc");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_DAYS) {
            throw ApiException.badRequest("range_too_long", "Khoảng thời gian tối đa " + MAX_DAYS + " ngày");
        }
        return new UsagePeriod(start, end, zone);
    }

    static ZoneId zone(String timeZone) {
        if (timeZone == null || timeZone.isBlank()) {
            return UTC;
        }
        String id = timeZone.strip();
        if (!REGION_IDS.contains(id)) {
            throw ApiException.badRequest("invalid_time_zone", "Múi giờ không hợp lệ");
        }
        return ZoneId.of(id);
    }

    /** Mốc bắt đầu (bao gồm). */
    public Instant start() {
        return from.atStartOfDay(zone).toInstant();
    }

    /** Mốc kết thúc (không bao gồm) = đầu ngày sau {@code to}. */
    public Instant endExclusive() {
        return to.plusDays(1).atStartOfDay(zone).toInstant();
    }

    /** Mọi ngày trong khoảng, tăng dần. */
    public List<LocalDate> dates() {
        List<LocalDate> dates = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            dates.add(d);
        }
        return dates;
    }
}

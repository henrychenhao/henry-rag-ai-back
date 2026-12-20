package com.henry.rag.utils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;

/**
 * 资料生命周期时间解析：统一处理日期（yyyy-MM-dd）、完整时间（yyyy-MM-dd HH:mm:ss）与 ISO 格式。
 *
 * <p>纯日期按语义区分：失效时间取当天 23:59:59，生效时间取当天 00:00:00。</p>
 */
public final class LifecycleDates {

    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private LifecycleDates() {
    }

    /**
     * 解析失效时间：空串返回 null；yyyy-MM-dd 按当天 23:59:59 失效。
     */
    public static Date parseDue(String raw) {
        return parse(raw, true);
    }

    /**
     * 解析生效时间：空串返回 null；yyyy-MM-dd 按当天 00:00:00 生效。
     */
    public static Date parseStart(String raw) {
        return parse(raw, false);
    }

    private static Date parse(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String value = raw.trim();
        ZoneId zone = ZoneId.systemDefault();
        try {
            if (value.length() == 10) {
                LocalDate date = LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE);
                LocalDateTime dateTime = endOfDay ? date.atTime(23, 59, 59) : date.atStartOfDay();
                return Date.from(dateTime.atZone(zone).toInstant());
            }
            if (value.contains("T")) {
                return Date.from(LocalDateTime.parse(value, DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(zone).toInstant());
            }
            return Date.from(LocalDateTime.parse(value, FULL).atZone(zone).toInstant());
        } catch (Exception e) {
            throw new IllegalArgumentException("时间格式不正确，应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
        }
    }
}

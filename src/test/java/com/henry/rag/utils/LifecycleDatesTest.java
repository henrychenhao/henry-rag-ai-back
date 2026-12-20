package com.henry.rag.utils;

import org.junit.jupiter.api.Test;

import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LifecycleDatesTest {

    @Test
    void parsesDateOnlyByStartOrEndOfDay() {
        assertNull(LifecycleDates.parseDue(""));
        assertNull(LifecycleDates.parseStart(null));

        ZonedDateTime due = LifecycleDates.parseDue("2026-12-31").toInstant().atZone(ZoneId.systemDefault());
        assertEquals(2026, due.getYear());
        assertEquals(23, due.getHour());
        assertEquals(59, due.getMinute());

        ZonedDateTime start = LifecycleDates.parseStart("2026-12-31").toInstant().atZone(ZoneId.systemDefault());
        assertEquals(0, start.getHour());
        assertEquals(0, start.getMinute());
    }

    @Test
    void parsesFullDateTimeAndRejectsInvalid() {
        ZonedDateTime full = LifecycleDates.parseDue("2026-12-31 08:30:00").toInstant().atZone(ZoneId.systemDefault());
        assertEquals(8, full.getHour());
        assertEquals(30, full.getMinute());
        assertThrows(IllegalArgumentException.class, () -> LifecycleDates.parseDue("2026/12/31"));
    }
}

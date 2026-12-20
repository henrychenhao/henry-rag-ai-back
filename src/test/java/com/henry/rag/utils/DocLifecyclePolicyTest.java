package com.henry.rag.utils;

import com.henry.rag.entity.AliOssFile;
import org.junit.jupiter.api.Test;

import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资料生命周期规则单测。
 */
class DocLifecyclePolicyTest {

    private static final long DAY = 24L * 60 * 60 * 1000;

    private AliOssFile file(String status, Date effectiveTo) {
        return AliOssFile.builder()
                .id(1).fileName("制度.doc").docStatus(status).effectiveTo(effectiveTo).build();
    }

    @Test
    void activeStatusIgnoresDateButIsActiveRespectsEffectiveTo() {
        Date now = new Date();
        AliOssFile active = file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() + 3 * DAY));
        assertTrue(DocLifecyclePolicy.isActive(active, now));
        assertTrue(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_ACTIVE, null), now));
        assertTrue(DocLifecyclePolicy.isActive(file(null, null), now));

        assertFalse(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() - 1000)), now));
        assertFalse(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_SUPERSEDED, null), now));
        assertFalse(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_EXPIRED, null), now));
        assertFalse(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_ARCHIVED, null), now));
        assertFalse(DocLifecyclePolicy.isActive(file(DocVersioning.STATUS_DELETED, null), now));
        assertFalse(DocLifecyclePolicy.isActive(null, now));
    }

    @Test
    void nextDueDatePrefersEffectiveToThenFallsBackToReviewCycle() {
        Date to = new Date(1700000000000L);
        assertEquals(to, DocLifecyclePolicy.nextDueDate(file(DocVersioning.STATUS_ACTIVE, to)));

        Date from = new Date(1700000000000L);
        AliOssFile noTo = AliOssFile.builder()
                .docStatus(DocVersioning.STATUS_ACTIVE).effectiveFrom(from).reviewCycleDays(30).build();
        assertEquals(from.getTime() + 30 * DAY, DocLifecyclePolicy.nextDueDate(noTo).getTime());

        AliOssFile noToNoFrom = AliOssFile.builder()
                .docStatus(DocVersioning.STATUS_ACTIVE).createTime(from).reviewCycleDays(10).build();
        assertEquals(from.getTime() + 10 * DAY, DocLifecyclePolicy.nextDueDate(noToNoFrom).getTime());

        assertNull(DocLifecyclePolicy.nextDueDate(file(DocVersioning.STATUS_ACTIVE, null)));
        assertNull(DocLifecyclePolicy.nextDueDate(null));
    }

    @Test
    void shouldExpireOnlyWhenActiveStatusAndDuePassed() {
        Date now = new Date();
        assertTrue(DocLifecyclePolicy.shouldExpire(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() - DAY)), now));
        assertFalse(DocLifecyclePolicy.shouldExpire(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() + DAY)), now));
        assertFalse(DocLifecyclePolicy.shouldExpire(file(DocVersioning.STATUS_EXPIRED, new Date(now.getTime() - DAY)), now));
        assertFalse(DocLifecyclePolicy.shouldExpire(file(DocVersioning.STATUS_ACTIVE, null), now));
    }

    @Test
    void shouldRemindWithinWindowOnly() {
        Date now = new Date();
        assertTrue(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() + 3 * DAY)), now, 7));
        assertTrue(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() + 6 * DAY + 23 * 3600 * 1000L)), now, 7));
        assertFalse(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() + 8 * DAY)), now, 7));
        assertFalse(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_ACTIVE, new Date(now.getTime() - DAY)), now, 7));
        assertFalse(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_SUPERSEDED, new Date(now.getTime() + DAY)), now, 7));
        assertFalse(DocLifecyclePolicy.shouldRemind(file(DocVersioning.STATUS_ACTIVE, null), now, 7));
    }

    @Test
    void daysUntilRoundsToNearestDayAndHandlesPast() {
        Date now = new Date();
        assertEquals(2, DocLifecyclePolicy.daysUntil(new Date(now.getTime() + 2 * DAY + 1000L), now));
        assertEquals(2, DocLifecyclePolicy.daysUntil(new Date(now.getTime() + 2 * DAY - 1000L), now));
        assertEquals(1, DocLifecyclePolicy.daysUntil(new Date(now.getTime() + 1000L), now));
        assertTrue(DocLifecyclePolicy.daysUntil(new Date(now.getTime() - 2 * DAY - 1000L), now) <= -2);
    }
}

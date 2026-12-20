package com.henry.rag.utils;

import com.henry.rag.entity.AliOssFile;

import java.util.Date;

/**
 * 资料生命周期规则（纯计算，便于单测）：
 * 生效判定、到期日计算、到期/临期提醒窗口。
 */
public final class DocLifecyclePolicy {

    /** 到期前多少天进入临期提醒 */
    public static final int DEFAULT_REMIND_DAYS = 7;
    /** 续期未指定天数时的默认有效期 */
    public static final int DEFAULT_RENEW_DAYS = 365;
    /** 未指定复核周期时的默认复核周期 */
    public static final int DEFAULT_REVIEW_CYCLE_DAYS = 365;

    public static final String NOTICE_EXPIRING = "EXPIRING";
    public static final String NOTICE_EXPIRED = "EXPIRED";
    public static final String NOTICE_PENDING = "PENDING";
    public static final String NOTICE_DONE = "DONE";
    public static final String NOTICE_CLOSED = "CLOSED";
    public static final String ACTION_RENEW = "RENEW";
    public static final String ACTION_OFFLINE = "OFFLINE";
    public static final String ACTION_SUPERSEDED = "SUPERSEDED";
    public static final String ACTION_DELETED = "DELETED";
    public static final String ACTION_RESTORE = "RESTORE";

    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    private DocLifecyclePolicy() {
    }

    /**
     * 状态本身是否仍处于生效态（忽略到期时间）。
     */
    public static boolean isActiveStatus(AliOssFile file) {
        return isActiveStatus(file == null ? null : file.getDocStatus());
    }

    public static boolean isActiveStatus(String docStatus) {
        return docStatus == null || docStatus.isBlank() || DocVersioning.STATUS_ACTIVE.equalsIgnoreCase(docStatus);
    }

    /**
     * 资料当前是否可被检索/问答引用：状态为 ACTIVE，且未超过失效时间。
     */
    public static boolean isActive(AliOssFile file) {
        return isActive(file, new Date());
    }

    public static boolean isActive(AliOssFile file, Date now) {
        if (file == null || !isActiveStatus(file.getDocStatus())) {
            return false;
        }
        Date effectiveTo = file.getEffectiveTo();
        Date at = now == null ? new Date() : now;
        return effectiveTo == null || effectiveTo.after(at);
    }

    /**
     * 下一次到期/复核时间：优先失效时间；未设置失效时间但设置了复核周期时，
     * 按（生效时间，缺省用创建时间）+ 复核周期推算。
     */
    public static Date nextDueDate(AliOssFile file) {
        if (file == null) {
            return null;
        }
        if (file.getEffectiveTo() != null) {
            return file.getEffectiveTo();
        }
        Integer cycle = file.getReviewCycleDays();
        if (cycle == null || cycle <= 0) {
            return null;
        }
        Date base = file.getEffectiveFrom() != null ? file.getEffectiveFrom() : file.getCreateTime();
        if (base == null) {
            return null;
        }
        return new Date(base.getTime() + cycle * DAY_MS);
    }

    /**
     * 状态仍为生效，但到期时间已过 → 应由扫描任务置为 EXPIRED。
     */
    public static boolean shouldExpire(AliOssFile file, Date now) {
        if (file == null || !isActiveStatus(file.getDocStatus())) {
            return false;
        }
        Date due = nextDueDate(file);
        Date at = now == null ? new Date() : now;
        return due != null && !due.after(at);
    }

    /**
     * 状态生效且尚未到期，但距离到期不超过 remindDays 天 → 进入临期提醒。
     */
    public static boolean shouldRemind(AliOssFile file, Date now, int remindDays) {
        if (file == null || !isActiveStatus(file.getDocStatus())) {
            return false;
        }
        Date due = nextDueDate(file);
        Date at = now == null ? new Date() : now;
        if (due == null || !due.after(at)) {
            return false;
        }
        long window = Math.max(remindDays, 0) * DAY_MS;
        return due.getTime() - at.getTime() <= window;
    }

    /**
     * 距离到期还有多少天（四舍五入到天；不足 1 天按 1 天显示，已过期返回负数或 0）。
     */
    public static long daysUntil(Date due, Date now) {
        if (due == null) {
            return Long.MAX_VALUE;
        }
        Date at = now == null ? new Date() : now;
        long diff = due.getTime() - at.getTime();
        if (diff <= 0) {
            return diff / DAY_MS;
        }
        long days = (diff + DAY_MS / 2) / DAY_MS;
        return Math.max(1, days);
    }
}

package com.henry.rag.pojo.vo;

import lombok.Builder;
import lombok.Data;

import java.util.Date;

/**
 * 资料生命周期扫描结果。
 */
@Data
@Builder
public class LifecycleScanVO {

    /** 本次扫描置为已过期的资料数 */
    private int expiredCount;

    /** 本次新产生/更新的临期提醒数 */
    private int remindedCount;

    /** 本次新产生的提醒条数（系统计数的仍为 remindedCount，新提醒会触发推送） */
    private int newNoticeCount;

    /** 扫描时间 */
    private Date scannedAt;
}

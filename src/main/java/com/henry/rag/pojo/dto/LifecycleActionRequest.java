package com.henry.rag.pojo.dto;

import lombok.Data;

import java.util.List;

/**
 * 资料生命周期操作请求（续期 / 下线共用）。
 */
@Data
public class LifecycleActionRequest {

    /** 要操作的文件 ID 列表（ali_oss_file.id） */
    private List<Long> ids;

    /** 新的失效时间，格式 yyyy-MM-dd（当天 23:59:59 失效）或 yyyy-MM-dd HH:mm:ss；为空则按复核周期/默认周期推算 */
    private String effectiveTo;

    /** 复核周期（天），可选；续期时同步更新 */
    private Integer reviewCycleDays;

    /** 资料负责人，可选；续期时同步更新 */
    private String owner;
}

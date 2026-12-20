package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * 资料属性编辑请求。
 *
 * <p>字段为 null 表示不修改；字符串传空串表示清空（如清空负责人、清空失效时间即长期有效）；
 * reviewCycleDays 传 0 或负数表示清空复核周期。</p>
 */
@Data
public class FileMetaUpdateRequest {

    /** 文件 ID（ali_oss_file.id） */
    private Long id;

    /** 资料负责人 */
    private String owner;

    /** 复核周期（天），<=0 表示清空 */
    private Integer reviewCycleDays;

    /** 生效时间，支持 yyyy-MM-dd / yyyy-MM-dd HH:mm:ss */
    private String effectiveFrom;

    /** 失效时间，支持 yyyy-MM-dd（当天 23:59:59 失效）/ yyyy-MM-dd HH:mm:ss */
    private String effectiveTo;
}

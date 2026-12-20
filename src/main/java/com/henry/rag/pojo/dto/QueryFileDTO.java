package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * @Title: QueryFileDTO
 * @Author Henry
 * @Package com.Henry.rag.pojo.dto
 * @Date 2025/2/8 21:31
 * @description: 查找文件dto
 */
@Data
public class QueryFileDTO {
    private Integer page;
    private Integer pageSize;
    private String fileName;

    /** 状态筛选：ACTIVE / SUPERSEDED / EXPIRED / ARCHIVED，为空查全部 */
    private String docStatus;
}

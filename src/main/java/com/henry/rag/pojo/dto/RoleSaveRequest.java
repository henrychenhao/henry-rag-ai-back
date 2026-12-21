package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * 角色新增/编辑请求
 */
@Data
public class RoleSaveRequest {
    private Long id;
    private String code;
    private String name;
    private String description;
}

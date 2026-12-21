package com.henry.rag.pojo.dto;

import lombok.Data;

import java.util.List;

/**
 * 替换角色资料授权请求
 */
@Data
public class RoleResourceRequest {
    private Long roleId;
    private List<RoleResourceItem> items;
}

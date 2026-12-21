package com.henry.rag.pojo.dto;

import lombok.Data;

import java.util.List;

/**
 * 分配用户角色请求
 */
@Data
public class UserRoleRequest {
    private Long userId;
    private List<Long> roleIds;
}

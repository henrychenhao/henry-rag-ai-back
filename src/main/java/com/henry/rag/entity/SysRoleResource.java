package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * 角色-资源授权（文档级 ACL）
 */
@TableName("sys_role_resource")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysRoleResource {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long roleId;
    private String resourceType;
    private String resourceId;
    private String permission;
    private LocalDateTime createTime;
}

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
 * 访问审计日志
 */
@TableName("sys_audit_log")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SysAuditLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String action;
    private String resourceType;
    private String resourceId;
    private String detail;
    private String result;
    private LocalDateTime createTime;
}

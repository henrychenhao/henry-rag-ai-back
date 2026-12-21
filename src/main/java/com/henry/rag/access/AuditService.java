package com.henry.rag.access;

import com.henry.rag.entity.SysAuditLog;
import com.henry.rag.mapper.SysAuditLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 访问审计：记录登录、问答范围、资料读写与越权拒绝事件。
 * 审计写入失败只记日志，不影响业务主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {

    private static final int MAX_DETAIL_CHARS = 1900;

    private final SysAuditLogMapper auditLogMapper;

    public void allow(Long userId, String action, String resourceType, String resourceId, String detail) {
        write(userId, action, resourceType, resourceId, detail, "ALLOW");
    }

    public void deny(Long userId, String action, String resourceType, String resourceId, String detail) {
        write(userId, action, resourceType, resourceId, detail, "DENY");
    }

    private void write(Long userId, String action, String resourceType, String resourceId, String detail, String result) {
        try {
            auditLogMapper.insert(SysAuditLog.builder()
                    .userId(userId == null ? 0L : userId)
                    .action(action)
                    .resourceType(resourceType)
                    .resourceId(truncate(resourceId, 500))
                    .detail(truncate(detail, MAX_DETAIL_CHARS))
                    .result(result)
                    .createTime(LocalDateTime.now())
                    .build());
        } catch (Exception e) {
            log.warn("写入访问审计日志失败（action={}）: {}", action, e.getMessage());
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}

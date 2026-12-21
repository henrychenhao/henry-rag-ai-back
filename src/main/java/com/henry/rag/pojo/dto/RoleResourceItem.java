package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * 单条文档授权：resourceId 为 doc_key，permission 为 VIEW / MANAGE
 */
@Data
public class RoleResourceItem {
    private String resourceId;
    private String permission;
}

package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * 原文件定位请求。
 */
@Data
public class SourceLocateRequest {

    /** 知识库文件 ID（ali_oss_file.id，可为负数种子 ID） */
    private Long fileId;

    /** 分片序号（仅用于展示，可不传） */
    private Integer chunkIndex;

    /** 分片原文（用于在原文中定位，可不传；不传时仅打开原文件） */
    private String needle;
}

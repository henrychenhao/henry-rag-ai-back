package com.henry.rag.pojo.vo;

import lombok.Builder;
import lombok.Data;

/**
 * 单个分片预览项
 */
@Data
@Builder
public class ChunkItemVO {

    /** 分片序号，从 0 开始 */
    private Integer index;

    /** 分片文本内容 */
    private String content;

    /** 分片字符数 */
    private Integer charCount;
}

package com.henry.rag.pojo.vo;

import com.henry.rag.utils.VersionDiffUtil;
import lombok.Builder;
import lombok.Data;

import java.util.List;

/**
 * 资料两个版本之间的正文对比结果。
 */
@Data
@Builder
public class VersionDiffVO {

    private Long fromId;
    private Long toId;
    private String fromFileName;
    private String toFileName;
    private Integer fromVersion;
    private Integer toVersion;
    private Integer fromChunkCount;
    private Integer toChunkCount;

    /** 新增行数 */
    private int added;
    /** 删除行数 */
    private int removed;
    /** 未变化行数 */
    private int unchanged;
    /** 两个版本正文是否完全一致 */
    private boolean identical;
    /** 正文过长，仅对比了前 N 行 */
    private boolean truncated;

    /** 对比片段：add / del / equal / gap */
    private List<VersionDiffUtil.DiffLine> lines;

    /** 说明文案（一致、截断、格式不支持等） */
    private String message;
}

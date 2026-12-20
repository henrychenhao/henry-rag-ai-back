package com.henry.rag.rag;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/**
 * 生成后校验发现的一条问题。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class GroundingIssue {

    /** 回答中的数字在引用资料里找不到依据 */
    public static final String TYPE_NUMBER = "NUMBER";
    /** 事实性结论句没有标注来源编号 */
    public static final String TYPE_CITATION = "CITATION";
    /** 大模型核查判定该结论缺少资料支撑 */
    public static final String TYPE_CLAIM = "CLAIM";

    private String type;
    /** 出现问题/被质疑的原句（截断） */
    private String sentence;
    /** 面向用户的问题说明 */
    private String detail;
    /** 相关来源编号 */
    private List<Integer> sources;
}

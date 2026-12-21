package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

/**
 * 评估集用例：标准问题、期望来源文件、期望答案要点以及是否为「知识库无答案」的拒答题。
 *
 * @TableName kb_eval_case
 */
@TableName("kb_eval_case")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalCase {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 评估问题 */
    private String question;

    /** 分类（如 制度条款 / 分班统计 / 不可回答校验） */
    private String category;

    /** 期望命中的来源文件名（JSON 数组字符串） */
    private String expectedFiles;

    /** 期望答案中出现的关键词/数字（JSON 数组字符串） */
    private String expectedKeywords;

    /** 是否为知识库中无答案的问题（1 是 / 0 否），用于校验拒答准确率 */
    private Integer unanswerable;

    /** 是否启用（1 启用 / 0 停用） */
    private Integer enabled;

    /** 多轮用例的前置对话问题（JSON 数组字符串）；非空时评估会在同一会话中先执行这些轮次 */
    private String history;

    /** 备注 */
    private String remark;

    private Date createTime;

    private Date updateTime;
}

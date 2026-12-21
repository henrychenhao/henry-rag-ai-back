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
 * 一次评估运行：汇总指标与逐题明细（resultJson）。
 *
 * @TableName kb_eval_run
 */
@TableName("kb_eval_run")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 状态：RUNNING / DONE / FAILED */
    private String status;

    /** 用例总数 */
    private Integer total;

    /** 已执行用例数 */
    private Integer progressCurrent;

    /** 计划执行用例数 */
    private Integer progressTotal;

    /** 来源召回率 */
    private Double sourceRecall;

    /** 上下文精度 */
    private Double contextPrecision;

    /** 忠实度（无数字/语义无依据问题的可回答用例占比，仅缺引用不计为无依据） */
    private Double faithfulness;

    /** 引用覆盖率（回答带有效 [n] 的可回答用例占比） */
    private Double citationCoverage;

    /** 拒答准确率 */
    private Double refusalAccuracy;

    /** 答案要点命中率 */
    private Double keywordHitRate;

    /** 平均回答耗时（毫秒） */
    private Double avgLatencyMs;

    /** 逐题结果明细（JSON 数组） */
    private String resultJson;

    /** 失败原因 */
    private String errorMessage;

    /** 触发方式：manual / scheduled */
    private String triggerSource;

    private Date createTime;

    private Date finishTime;
}

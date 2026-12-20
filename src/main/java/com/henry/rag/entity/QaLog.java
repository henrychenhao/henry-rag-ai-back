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
 * 线上问答日志：记录每次问答的路由、引用、拒答、校验结果与用户反馈，
 * 用于统计无引用回答率、校验告警率、拒答率与点赞率，反推 bad case 属于哪一层。
 *
 * @TableName kb_qa_log
 */
@TableName("kb_qa_log")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class QaLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long sessionId;

    /** 用户问题 */
    private String question;

    /** 路由模式：vector / scoped_vector / structured_sql / map_reduce / tool_calling */
    private String mode;

    /** 是否给出有效回答（非拒答、非空） */
    private Integer answered;

    /** 回答中是否包含有效 [n] 引用 */
    private Integer hasCitation;

    /** 是否为拒答（未检索到 / 未找到等） */
    private Integer refused;

    /** 回答携带的来源引用条数 */
    private Integer referenceCount;

    /** 生成后校验状态：PASS / WARN / SKIPPED / null */
    private String groundingStatus;

    /** 生成后校验问题数 */
    private Integer groundingIssueCount;

    /** 从提问到回答结束的耗时（毫秒） */
    private Integer latencyMs;

    /** 用户反馈：UP / DOWN */
    private String feedback;

    /** 用户反馈备注 */
    private String feedbackNote;

    private Date feedbackTime;

    private Date createTime;
}

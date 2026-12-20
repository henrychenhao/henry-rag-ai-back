package com.henry.rag.pojo.dto;

import lombok.Data;

/**
 * 回答反馈（点赞 / 点踩）请求
 */
@Data
public class FeedbackRequest {
    /** kb_qa_log.id（随 SSE qa 事件下发，历史消息在 meta.qaId 中） */
    private Long id;
    /** UP 或 DOWN */
    private String rating;
    /** 反馈备注（可选） */
    private String note;
}

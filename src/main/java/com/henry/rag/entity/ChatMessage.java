package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 会话消息，历史展示用（区别于 Redis 中的 LLM 工作记忆）
 *
 * @TableName chat_message
 */
@TableName(value = "chat_message")
@Data
public class ChatMessage {

    /** 主键id */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属会话ID */
    private Long sessionId;

    /** 消息角色：user / assistant */
    private String role;

    /** 消息内容（Markdown 文本） */
    private String content;

    /** 助手消息的路由与来源引用元信息（RagMeta JSON），用于历史会话还原 [n] 引用与溯源片段 */
    private String meta;

    /** 创建时间 */
    private Date createTime;
}

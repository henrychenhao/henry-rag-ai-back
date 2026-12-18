package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.util.Date;

/**
 * 问答会话，一个用户可创建多个会话，会话内消息按时间排列
 *
 * @TableName chat_session
 */
@TableName(value = "chat_session")
@Data
public class ChatSession {

    /** 主键id */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属用户ID */
    private Long userId;

    /** 会话标题（创建后首条提问自动截断生成） */
    private String title;

    /** 创建时间 */
    private Date createTime;

    /** 最后活跃时间，会话列表按此倒序 */
    private Date updateTime;
}

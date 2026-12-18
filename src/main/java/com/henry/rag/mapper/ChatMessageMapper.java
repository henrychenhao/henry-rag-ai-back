package com.henry.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.henry.rag.entity.ChatMessage;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会话消息表 Mapper
 */
@Mapper
public interface ChatMessageMapper extends BaseMapper<ChatMessage> {
}

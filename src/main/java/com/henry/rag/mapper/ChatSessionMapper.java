package com.henry.rag.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.henry.rag.entity.ChatSession;
import org.apache.ibatis.annotations.Mapper;

/**
 * 会话表 Mapper
 */
@Mapper
public interface ChatSessionMapper extends BaseMapper<ChatSession> {
}

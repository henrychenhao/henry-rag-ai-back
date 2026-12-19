package com.henry.rag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.henry.rag.entity.ChatMessage;
import com.henry.rag.entity.ChatSession;
import com.henry.rag.mapper.ChatMessageMapper;
import com.henry.rag.mapper.ChatSessionMapper;
import com.henry.rag.service.ChatSessionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collections;
import java.util.Date;
import java.util.List;

/**
 * 会话服务实现：MySQL 承担历史展示存储，Redis（ChatMemory）仍是 LLM 工作记忆
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatSessionServiceImpl extends ServiceImpl<ChatSessionMapper, ChatSession>
        implements ChatSessionService {

    /** 会话标题最大长度（首条提问截断） */
    private static final int TITLE_MAX_LENGTH = 30;

    /** 消息角色常量 */
    private static final String ROLE_USER = "user";
    private static final String ROLE_ASSISTANT = "assistant";

    private final ChatMessageMapper chatMessageMapper;

    @Override
    public ChatSession createSession(Long userId, String title) {
        ChatSession session = new ChatSession();
        session.setUserId(userId);
        session.setTitle(truncateTitle(title));
        Date now = new Date();
        session.setCreateTime(now);
        session.setUpdateTime(now);
        this.save(session);
        log.info("用户{}创建会话{}，标题：{}", userId, session.getId(), session.getTitle());
        return session;
    }

    @Override
    public List<ChatSession> listSessions(Long userId) {
        return this.list(new LambdaQueryWrapper<ChatSession>()
                .eq(ChatSession::getUserId, userId)
                .orderByDesc(ChatSession::getUpdateTime));
    }

    @Override
    public List<ChatMessage> listMessages(Long sessionId, Long userId) {
        if (!isValidOwner(sessionId, userId)) {
            return Collections.emptyList();
        }
        return chatMessageMapper.selectList(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getSessionId, sessionId)
                .orderByAsc(ChatMessage::getCreateTime)
                .orderByAsc(ChatMessage::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteSession(Long sessionId, Long userId) {
        if (!isValidOwner(sessionId, userId)) {
            return;
        }
        chatMessageMapper.delete(new LambdaQueryWrapper<ChatMessage>()
                .eq(ChatMessage::getSessionId, sessionId));
        this.removeById(sessionId);
        log.info("用户{}删除会话{}", userId, sessionId);
    }

    @Override
    public void saveMessage(Long sessionId, String role, String content) {
        saveMessage(sessionId, role, content, null);
    }

    @Override
    public void saveMessage(Long sessionId, String role, String content, String meta) {
        ChatMessage message = new ChatMessage();
        message.setSessionId(sessionId);
        message.setRole(role);
        message.setContent(content);
        message.setMeta(meta);
        message.setCreateTime(new Date());
        chatMessageMapper.insert(message);

        // 会话活跃时间刷新；首条提问时用提问内容生成标题
        ChatSession session = this.getById(sessionId);
        if (session != null) {
            boolean needTitle = ROLE_USER.equals(role)
                    && (session.getTitle() == null || session.getTitle().isBlank());
            if (needTitle) {
                session.setTitle(truncateTitle(content));
            }
            session.setUpdateTime(new Date());
            this.updateById(session);
        }
    }

    @Override
    public boolean isValidOwner(Long sessionId, Long userId) {
        if (sessionId == null || userId == null) {
            return false;
        }
        ChatSession session = this.getById(sessionId);
        return session != null && userId.equals(session.getUserId());
    }

    /** 首条提问截断为标题，空内容兜底为默认标题 */
    private String truncateTitle(String raw) {
        if (raw == null || raw.isBlank()) {
            return "新对话";
        }
        String trimmed = raw.strip();
        return trimmed.length() > TITLE_MAX_LENGTH
                ? trimmed.substring(0, TITLE_MAX_LENGTH) + "…"
                : trimmed;
    }
}

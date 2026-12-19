package com.henry.rag.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.henry.rag.entity.ChatMessage;
import com.henry.rag.entity.ChatSession;

import java.util.List;

/**
 * 问答会话服务：会话增删查、消息落库与查询
 *
 * @author Henry
 */
public interface ChatSessionService extends IService<ChatSession> {

    /**
     * 创建新会话
     *
     * @param userId 所属用户ID
     * @param title  会话标题（前端传首条提问，超长由后端截断）
     * @return 会话实体
     */
    ChatSession createSession(Long userId, String title);

    /**
     * 查询用户会话列表（按最后活跃时间倒序）
     *
     * @param userId 用户ID
     * @return 会话列表
     */
    List<ChatSession> listSessions(Long userId);

    /**
     * 查询会话内的历史消息（按时间正序）
     *
     * @param sessionId 会话ID
     * @param userId    当前用户ID，用于越权校验
     * @return 消息列表
     */
    List<ChatMessage> listMessages(Long sessionId, Long userId);

    /**
     * 删除会话及其全部消息
     *
     * @param sessionId 会话ID
     * @param userId    当前用户ID，用于越权校验
     */
    void deleteSession(Long sessionId, Long userId);

    /**
     * 保存一条消息；若是该会话首条提问，则同步生成会话标题并刷新活跃时间
     *
     * @param sessionId 会话ID
     * @param role      user / assistant
     * @param content   消息内容
     */
    void saveMessage(Long sessionId, String role, String content);

    /**
     * 保存一条带元信息的消息（助手回答可带 RagMeta JSON，便于历史会话还原引用与溯源片段）
     *
     * @param sessionId 会话ID
     * @param role      user / assistant
     * @param content   消息内容
     * @param meta      元信息 JSON，可为空
     */
    void saveMessage(Long sessionId, String role, String content, String meta);

    /**
     * 会话归属校验：存在且属于该用户
     *
     * @param sessionId 会话ID
     * @param userId    用户ID
     * @return 是否有效
     */
    boolean isValidOwner(Long sessionId, Long userId);
}

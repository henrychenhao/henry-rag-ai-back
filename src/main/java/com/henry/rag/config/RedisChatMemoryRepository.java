package com.henry.rag.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 Redis 的对话记忆存储，替代默认的 InMemoryChatMemoryRepository。
 *
 * <p>存储结构：Redis List，key = chat:memory:{conversationId}，
 * 每个元素为 JSON（{"type":"USER","text":"..."}），保持窗口内消息顺序。</p>
 *
 * <p>过期策略：每次写入刷新 TTL（7 天），长期不活跃的会话由 Redis 自动清理，无需人工维护。</p>
 *
 * <p>写入语义：MessageWindowChatMemory 每轮以"全量窗口"调用 saveAll，故先删后写保证一致。</p>
 *
 * <p>接入方式：ChatMemoryAutoConfiguration 的两个 @Bean 均带 @ConditionalOnMissingBean，
 * 注册本组件后 InMemory 实现自动退避，MessageWindowChatMemory 自动包装本仓库，
 * ChatController / AiRagController 注入的 ChatMemory 无需任何改动。</p>
 *
 * <p>异常分支：单条消息序列化/反序列化失败仅丢弃该条并记录日志，不中断对话；
 * Redis 连接异常向上抛出，由调用方（ChatClient Advisor）处理。</p>
 */
@Slf4j
@Component
public class RedisChatMemoryRepository implements ChatMemoryRepository {

    /** Redis key 前缀，拼接会话 ID 使用 */
    private static final String KEY_PREFIX = "chat:memory:";

    /** 会话记忆过期时间：7 天不活跃自动清除 */
    private static final Duration MEMORY_TTL = Duration.ofDays(7);

    /** SCAN 命令每批扫描的 key 数量 */
    private static final long SCAN_BATCH_SIZE = 100L;

    /** 消息序列化 Map 的初始容量（type + text 两个键） */
    private static final int MESSAGE_MAP_CAPACITY = 4;

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public RedisChatMemoryRepository(StringRedisTemplate redisTemplate, ObjectMapper objectMapper) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    @Override
    public List<String> findConversationIds() {
        List<String> conversationIds = new ArrayList<>();
        ScanOptions options = ScanOptions.scanOptions()
                .match(KEY_PREFIX + "*")
                .count(SCAN_BATCH_SIZE)
                .build();
        try (Cursor<String> cursor = redisTemplate.scan(options)) {
            cursor.forEachRemaining(key -> conversationIds.add(key.substring(KEY_PREFIX.length())));
        }
        return conversationIds;
    }

    @Override
    public List<Message> findByConversationId(String conversationId) {
        List<String> rawMessages = redisTemplate.opsForList().range(key(conversationId), 0, -1);
        if (rawMessages == null || rawMessages.isEmpty()) {
            return new ArrayList<>();
        }
        List<Message> messages = new ArrayList<>(rawMessages.size());
        for (String raw : rawMessages) {
            Message message = deserialize(raw);
            if (message != null) {
                messages.add(message);
            }
        }
        return messages;
    }

    @Override
    public void saveAll(String conversationId, List<Message> messages) {
        String redisKey = key(conversationId);
        // MessageWindowChatMemory 传入的是裁剪后的全量窗口，先删后写保证与窗口一致
        redisTemplate.delete(redisKey);
        if (messages == null || messages.isEmpty()) {
            return;
        }
        List<String> jsonMessages = new ArrayList<>(messages.size());
        for (Message message : messages) {
            String json = serialize(message);
            if (json != null) {
                jsonMessages.add(json);
            }
        }
        if (jsonMessages.isEmpty()) {
            return;
        }
        redisTemplate.opsForList().rightPushAll(redisKey, jsonMessages);
        redisTemplate.expire(redisKey, MEMORY_TTL);
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        redisTemplate.delete(key(conversationId));
    }

    private String key(String conversationId) {
        return KEY_PREFIX + conversationId;
    }

    private String serialize(Message message) {
        try {
            Map<String, String> data = new HashMap<>(MESSAGE_MAP_CAPACITY);
            data.put("type", message.getMessageType().name());
            data.put("text", message.getText());
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            log.warn("对话记忆序列化失败，跳过该条消息：{}", e.getMessage());
            return null;
        }
    }

    private Message deserialize(String json) {
        try {
            Map<String, String> data = objectMapper.readValue(json, new TypeReference<Map<String, String>>() {
            });
            String type = data.get("type");
            String text = data.get("text");
            if (type == null || text == null) {
                log.warn("对话记忆数据缺少 type/text 字段，跳过该条");
                return null;
            }
            switch (MessageType.valueOf(type)) {
                case SYSTEM:
                    return new SystemMessage(text);
                case USER:
                    return new UserMessage(text);
                case ASSISTANT:
                    return new AssistantMessage(text);
                default:
                    log.warn("不支持的对话记忆消息类型：{}，跳过该条", type);
                    return null;
            }
        } catch (IllegalArgumentException e) {
            log.warn("对话记忆数据包含未知消息类型，跳过该条：{}", e.getMessage());
            return null;
        } catch (Exception e) {
            log.warn("对话记忆反序列化失败，跳过该条：{}", e.getMessage());
            return null;
        }
    }
}

package com.henry.rag.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RedisChatMemoryRepository 集成测试：直连本机 Redis（localhost:6379），
 * 不启动 Spring 容器，手动装配 Lettuce 连接工厂，验证 ChatMemoryRepository 四个方法的真实行为。
 */
class RedisChatMemoryRepositoryTest {

    private static final String TEST_CONVERSATION_ID = "test-conv-" + UUID.randomUUID();

    private LettuceConnectionFactory connectionFactory;
    private StringRedisTemplate redisTemplate;
    private RedisChatMemoryRepository repository;

    @BeforeEach
    void setUp() {
        connectionFactory = new LettuceConnectionFactory("localhost", 6379);
        connectionFactory.afterPropertiesSet();
        redisTemplate = new StringRedisTemplate();
        redisTemplate.setConnectionFactory(connectionFactory);
        redisTemplate.afterPropertiesSet();
        repository = new RedisChatMemoryRepository(redisTemplate, new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        repository.deleteByConversationId(TEST_CONVERSATION_ID);
        connectionFactory.destroy();
    }

    @Test
    void saveAndFind_shouldRoundTripAllMessageTypes() {
        List<Message> messages = List.of(
                new SystemMessage("你是知识库助手"),
                new UserMessage("刘星月在几班？"),
                new AssistantMessage("刘星月在一（6）班。")
        );
        repository.saveAll(TEST_CONVERSATION_ID, messages);

        List<Message> loaded = repository.findByConversationId(TEST_CONVERSATION_ID);
        assertEquals(3, loaded.size());
        assertEquals("你是知识库助手", loaded.get(0).getText());
        assertEquals("刘星月在几班？", loaded.get(1).getText());
        assertEquals("刘星月在一（6）班。", loaded.get(2).getText());
        assertSame(MessageType.SYSTEM, loaded.get(0).getMessageType());
        assertSame(MessageType.USER, loaded.get(1).getMessageType());
        assertSame(MessageType.ASSISTANT, loaded.get(2).getMessageType());
    }

    @Test
    void saveAll_shouldSetTtlOnRedisKey() {
        repository.saveAll(TEST_CONVERSATION_ID, List.of(new UserMessage("你好")));
        Long ttl = redisTemplate.getExpire("chat:memory:" + TEST_CONVERSATION_ID);
        assertNotNull(ttl);
        assertTrue(ttl > 0, "key 应设置 TTL 且值为秒数，实际=" + ttl);
    }

    @Test
    void saveAll_withEmptyList_shouldRemoveExistingMemory() {
        repository.saveAll(TEST_CONVERSATION_ID, List.of(new UserMessage("旧消息")));
        repository.saveAll(TEST_CONVERSATION_ID, List.of());
        assertTrue(repository.findByConversationId(TEST_CONVERSATION_ID).isEmpty());
        assertFalse(Boolean.TRUE.equals(redisTemplate.hasKey("chat:memory:" + TEST_CONVERSATION_ID)));
    }

    @Test
    void deleteByConversationId_shouldRemoveKey() {
        repository.saveAll(TEST_CONVERSATION_ID, List.of(new UserMessage("将被删除")));
        repository.deleteByConversationId(TEST_CONVERSATION_ID);
        assertTrue(repository.findByConversationId(TEST_CONVERSATION_ID).isEmpty());
    }

    @Test
    void findConversationIds_shouldContainSavedConversation() {
        repository.saveAll(TEST_CONVERSATION_ID, List.of(new UserMessage("会话存在")));
        List<String> ids = repository.findConversationIds();
        assertTrue(ids.contains(TEST_CONVERSATION_ID), "应能在 SCAN 结果中找到测试会话");
    }

    @Test
    void findByConversationId_withCorruptData_shouldSkipAndNotThrow() {
        // 负对照：手工写入脏数据 + 正常数据，反序列化失败的单条应被跳过
        String redisKey = "chat:memory:" + TEST_CONVERSATION_ID;
        redisTemplate.delete(redisKey);
        redisTemplate.opsForList().rightPushAll(redisKey, List.of(
                "这条不是合法JSON{{{",
                "{\"type\":\"USER\",\"text\":\"正常消息\"}",
                "{\"type\":\"UNKNOWN_TYPE\",\"text\":\"未知类型\"}"
        ));
        List<Message> loaded = repository.findByConversationId(TEST_CONVERSATION_ID);
        assertEquals(1, loaded.size(), "脏数据与未知类型应被跳过，仅保留 1 条");
        assertEquals("正常消息", loaded.get(0).getText());
    }
}

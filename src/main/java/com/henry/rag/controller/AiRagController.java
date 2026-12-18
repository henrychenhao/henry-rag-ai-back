/*
 * Copyright 2024 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package com.henry.rag.controller;


import com.henry.rag.annotation.Loggable;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.SensitiveWord;
import com.henry.rag.service.ChatSessionService;
import com.henry.rag.service.SensitiveWordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.PromptChatMemoryAdvisor;
import org.springframework.ai.chat.client.advisor.SimpleLoggerAdvisor;
import org.springframework.ai.chat.client.advisor.vectorstore.QuestionAnswerAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.time.LocalDate;
import java.util.Optional;
@Tag(name = "AiRagController", description = "Rag接口")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/ai")
public class AiRagController {

    // 对话代理
    ChatClient chatClient;
    VectorStore vectorStore;
    ChatSessionService chatSessionService;
    SensitiveWordService sensitiveWordService;

    /** Redis 对话记忆的 key 前缀，与用户 ID 拼接后实现按会话隔离 */
    private static final String SESSION_CONVERSATION_PREFIX = "session-";

    private static final String ROLE_ASSISTANT = "assistant";

    private static final String ROLE_USER = "user";

    private static final String DEFAULT_SYSTEM_PROMPT = """
                        你是「Henry RAG」知识库系统的智能问答助手，专注于基于用户上传的知识库文档提供准确、可靠的信息支持。
                        回答要求：
                        1. 优先依据知识库检索到的内容作答；若知识库中没有相关信息，如实说明，不要编造
                        2. 语气专业、简洁、直接，不使用表情符号
                        3. 使用中文回答
                        今天的日期：{current_data}
                        """;


    public AiRagController(ChatModel  chatModel, ChatMemory chatMemory,
                           VectorStore vectorStore, ChatSessionService chatSessionService,
                           SensitiveWordService sensitiveWordService) {
        this.chatClient = ChatClient.builder(chatModel)
                // 隐式
                .defaultSystem(DEFAULT_SYSTEM_PROMPT)
                .defaultAdvisors(
                        PromptChatMemoryAdvisor.builder(chatMemory).build(),
                        SimpleLoggerAdvisor.builder().build()
                )
                .build();
        this.vectorStore=vectorStore;
        this.chatSessionService=chatSessionService;
        this.sensitiveWordService=sensitiveWordService;
    }

    @Operation(summary = "rag post", description = "Rag对话接口POST版本，sessionId 用于会话隔离与历史落库")
    @PostMapping(value = "/rag" )
    @Loggable
    public Flux<String> generatePost(@RequestParam(value = "message", defaultValue = "你好") String message,
                                     @RequestParam(value = "sessionId", required = false) Long sessionId) throws IOException {

        Long userId = BaseContext.getCurrentId();
        // 会话隔离：有 sessionId 则按会话存记忆，否则退化为按用户存（兼容旧调用）
        String conversationId = sessionId != null
                ? SESSION_CONVERSATION_PREFIX + sessionId
                : String.valueOf(userId);

        // 用户提问落库（会话归属校验通过才存，防越权写）
        boolean sessionValid = sessionId != null && chatSessionService.isValidOwner(sessionId, userId);
        if (sessionValid) {
            chatSessionService.saveMessage(sessionId, ROLE_USER, message);
        }

        // 敏感词拦截：命中启用状态的敏感词直接返回提示，不进 LLM、不写 Redis 对话记忆；
        // 拦截回复仅存 MySQL 展示历史留审计，文案与 /chat/stream 口径一致
        Optional<SensitiveWord> hit = sensitiveWordService.findFirstHit(message);
        if (hit.isPresent()) {
            String blockReply = "包含敏感词:" + hit.get().getWord();
            if (sessionValid) {
                chatSessionService.saveMessage(sessionId, ROLE_ASSISTANT, blockReply);
            }
            return Flux.just(blockReply);
        }

        // 收集流式回答，流结束（完成/取消/异常）后统一落库，异常中断也保留已生成的部分
        StringBuilder answerCollector = new StringBuilder();
        return  chatClient.prompt()
                .user(message)
                .system(a -> a.param("current_data", LocalDate.now().toString()))
                .advisors(a -> a.param(ChatMemory.CONVERSATION_ID, conversationId))
                .advisors(QuestionAnswerAdvisor
                        .builder(vectorStore)
                        .searchRequest(
                                SearchRequest.builder().query(message).similarityThreshold(0.1).topK(20).build()
                        )
                        .build())
                .stream()// 流式方式
                .content()
                .doOnNext(answerCollector::append)
                .doFinally(signal -> {
                    String answer = answerCollector.toString();
                    if (sessionValid && !answer.isBlank()) {
                        chatSessionService.saveMessage(sessionId, ROLE_ASSISTANT, answer);
                    }
                });
    }
}


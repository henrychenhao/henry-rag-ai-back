package com.henry.rag.controller;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.henry.rag.annotation.Loggable;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.SensitiveWord;
import com.henry.rag.rag.RagOrchestrator;
import com.henry.rag.service.ChatSessionService;
import com.henry.rag.service.SensitiveWordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * RAG 问答接口：统一入口，内部由 {@link RagOrchestrator} 完成查询路由
 * （限定范围检索 / 结构化查询 / Map-Reduce 总结）。
 */
@Tag(name = "AiRagController", description = "Rag接口")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/ai")
public class AiRagController {

    /** Redis 对话记忆的 key 前缀，与用户 ID 拼接后实现按会话隔离 */
    private static final String SESSION_CONVERSATION_PREFIX = "session-";

    private static final String ROLE_ASSISTANT = "assistant";

    private static final String ROLE_USER = "user";

    private final RagOrchestrator ragOrchestrator;
    private final ChatSessionService chatSessionService;
    private final SensitiveWordService sensitiveWordService;

    public AiRagController(RagOrchestrator ragOrchestrator, ChatSessionService chatSessionService,
                           SensitiveWordService sensitiveWordService) {
        this.ragOrchestrator = ragOrchestrator;
        this.chatSessionService = chatSessionService;
        this.sensitiveWordService = sensitiveWordService;
    }

    @Operation(summary = "rag post", description = "Rag对话接口POST版本，支持 sources 限定检索范围与自动路由，SSE 输出 meta + message")
    @PostMapping(value = "/rag", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Loggable
    public Flux<ServerSentEvent<String>> generatePost(@RequestParam(value = "message", defaultValue = "你好") String message,
                                                      @RequestParam(value = "sessionId", required = false) Long sessionId,
                                                      @RequestParam(value = "sources", required = false) List<String> sources) {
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
        // 拦截回复仅存 MySQL 展示历史留审计
        Optional<SensitiveWord> hit = sensitiveWordService.findFirstHit(message);
        if (hit.isPresent()) {
            String blockReply = "包含敏感词:" + hit.get().getWord();
            if (sessionValid) {
                chatSessionService.saveMessage(sessionId, ROLE_ASSISTANT, blockReply);
            }
            return Flux.just(ServerSentEvent.<String>builder().event("message").data(blockReply).build());
        }

        // 收集流式回答与 meta（路由/来源引用），流结束（完成/取消/异常）后统一落库，异常中断也保留已生成的部分
        StringBuilder answerCollector = new StringBuilder();
        AtomicReference<String> metaCollector = new AtomicReference<>();
        AtomicReference<String> groundingCollector = new AtomicReference<>();
        return ragOrchestrator.answer(message, sources, conversationId)
                .doOnNext(event -> {
                    if ("meta".equals(event.event()) && event.data() != null) {
                        metaCollector.set(event.data());
                    }
                    if ("grounding".equals(event.event()) && event.data() != null) {
                        groundingCollector.set(event.data());
                    }
                    if ("message".equals(event.event()) && event.data() != null) {
                        answerCollector.append(event.data());
                    }
                })
                .doFinally(signal -> {
                    String answer = answerCollector.toString();
                    if (sessionValid && !answer.isBlank()) {
                        chatSessionService.saveMessage(sessionId, ROLE_ASSISTANT, answer,
                                mergeGroundingIntoMeta(metaCollector.get(), groundingCollector.get()));
                    }
                });
    }

    /**
     * 把流结束后下发的回答校验结果合并进 meta JSON，随消息历史一起持久化，
     * 重新打开会话时仍能看到当次回答的校验结论。
     */
    private static String mergeGroundingIntoMeta(String metaJson, String groundingJson) {
        if (metaJson == null || metaJson.isBlank() || groundingJson == null || groundingJson.isBlank()) {
            return metaJson;
        }
        try {
            JSONObject metaObj = JSON.parseObject(metaJson);
            if (metaObj == null) {
                return metaJson;
            }
            metaObj.put("grounding", JSON.parseObject(groundingJson));
            return metaObj.toJSONString();
        } catch (Exception e) {
            log.warn("合并回答校验结果到 meta 失败: {}", e.getMessage());
            return metaJson;
        }
    }
}

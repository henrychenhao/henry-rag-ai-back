package com.henry.rag.controller;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.annotation.Loggable;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.SensitiveWord;
import com.henry.rag.pojo.dto.FeedbackRequest;
import com.henry.rag.rag.RagOrchestrator;
import com.henry.rag.service.ChatSessionService;
import com.henry.rag.service.QaLogService;
import com.henry.rag.service.SensitiveWordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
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
    private final QaLogService qaLogService;
    private final AccessControlService accessControlService;

    /** 线上问答观测开关：关闭后不写 kb_qa_log，也不下发 qa 事件与反馈入口 */
    @Value("${kb.eval.online-logging-enabled:true}")
    private boolean qaLoggingEnabled = true;

    public AiRagController(RagOrchestrator ragOrchestrator, ChatSessionService chatSessionService,
                           SensitiveWordService sensitiveWordService, QaLogService qaLogService,
                           AccessControlService accessControlService) {
        this.ragOrchestrator = ragOrchestrator;
        this.chatSessionService = chatSessionService;
        this.sensitiveWordService = sensitiveWordService;
        this.qaLogService = qaLogService;
        this.accessControlService = accessControlService;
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

        // 线上观测：问答开始即落日志并下发 qa 事件（携带日志 ID），回答结束后回填模式、引用、拒答、校验与耗时
        long startedAt = System.currentTimeMillis();
        Long qaLogId = qaLoggingEnabled ? qaLogService.start(userId, sessionId, message) : null;
        Flux<ServerSentEvent<String>> qaEvent = qaLogId == null ? Flux.empty()
                : Flux.just(ServerSentEvent.<String>builder()
                .event("qa")
                .data(JSON.toJSONString(Map.of("id", qaLogId)))
                .build());

        // 收集流式回答与 meta（路由/来源引用），流结束（完成/取消/异常）后统一落库，异常中断也保留已生成的部分
        StringBuilder answerCollector = new StringBuilder();
        AtomicReference<String> metaCollector = new AtomicReference<>();
        AtomicReference<String> groundingCollector = new AtomicReference<>();
        Flux<ServerSentEvent<String>> stream = ragOrchestrator.answer(message, sources, conversationId)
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
                    if ("revision".equals(event.event()) && event.data() != null) {
                        // 生成后补齐了行内引用：以修订后的全文覆盖已流式输出的内容
                        answerCollector.setLength(0);
                        answerCollector.append(event.data());
                    }
                })
                .doFinally(signal -> {
                    String answer = answerCollector.toString();
                    if (sessionValid && !answer.isBlank()) {
                        chatSessionService.saveMessage(sessionId, ROLE_ASSISTANT, answer,
                                mergeMeta(metaCollector.get(), groundingCollector.get(), qaLogId));
                    }
                    if (qaLogId != null) {
                        qaLogService.finish(qaLogId, metaCollector.get(), groundingCollector.get(),
                                answer, System.currentTimeMillis() - startedAt);
                    }
                });
        return Flux.concat(qaEvent, stream);
    }

    @Operation(summary = "feedback", description = "回答反馈（点赞 UP / 点踩 DOWN），绑定到 SSE qa 事件下发的日志 ID 或历史消息 meta.qaId")
    @PostMapping("/feedback")
    public BaseResponse<String> feedback(@RequestBody FeedbackRequest request) {
        if (request == null || request.getId() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "缺少问答记录 ID");
        }
        try {
            Long currentId = BaseContext.getCurrentId();
            var existing = qaLogService.findById(request.getId());
            if (existing == null) {
                return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "问答记录不存在");
            }
            if (currentId != null && existing.getUserId() != null
                    && !currentId.equals(existing.getUserId())
                    && !accessControlService.isAdmin(currentId)) {
                return ResultUtils.error(ErrorCode.NO_AUTH_ERROR, "无权评价他人的回答");
            }
            boolean ok = qaLogService.feedback(request.getId(), request.getRating(), request.getNote());
            if (!ok) {
                return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "问答记录不存在");
            }
            return ResultUtils.success("反馈已记录");
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    /**
     * 把流结束后下发的回答校验结果与线上日志 ID 合并进 meta JSON，随消息历史一起持久化，
     * 重新打开会话时仍能看到当次回答的校验结论与反馈入口。
     */
    private static String mergeMeta(String metaJson, String groundingJson, Long qaLogId) {
        if ((metaJson == null || metaJson.isBlank())
                && (groundingJson == null || groundingJson.isBlank()) && qaLogId == null) {
            return metaJson;
        }
        try {
            JSONObject metaObj = metaJson == null || metaJson.isBlank()
                    ? new JSONObject() : JSON.parseObject(metaJson);
            if (metaObj == null) {
                metaObj = new JSONObject();
            }
            if (groundingJson != null && !groundingJson.isBlank()) {
                metaObj.put("grounding", JSON.parseObject(groundingJson));
            }
            if (qaLogId != null) {
                metaObj.put("qaId", qaLogId);
            }
            return metaObj.toJSONString();
        } catch (Exception e) {
            log.warn("合并回答校验结果到 meta 失败: {}", e.getMessage());
            return metaJson;
        }
    }
}

package com.henry.rag.controller;

import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.ChatMessage;
import com.henry.rag.entity.ChatSession;
import com.henry.rag.service.ChatSessionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * 会话管理：创建 / 列表 / 历史消息 / 删除
 */
@Tag(name = "ChatSessionController", description = "会话管理接口")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/session")
@RequiredArgsConstructor
public class ChatSessionController {

    private final ChatSessionService chatSessionService;

    @Operation(summary = "createSession", description = "创建会话，title 传首条提问内容")
    @PostMapping("/create")
    public BaseResponse<ChatSession> createSession(
            @RequestParam(value = "title", required = false) String title) {
        Long userId = BaseContext.getCurrentId();
        if (userId == null) {
            return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR);
        }
        return ResultUtils.success(chatSessionService.createSession(userId, title));
    }

    @Operation(summary = "listSession", description = "查询当前用户的会话列表，按活跃时间倒序")
    @GetMapping("/list")
    public BaseResponse<List<ChatSession>> listSessions() {
        Long userId = BaseContext.getCurrentId();
        if (userId == null) {
            return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR);
        }
        return ResultUtils.success(chatSessionService.listSessions(userId));
    }

    @Operation(summary = "listMessage", description = "查询会话历史消息，按时间正序")
    @GetMapping("/message/list")
    public BaseResponse<List<ChatMessage>> listMessages(
            @RequestParam("sessionId") Long sessionId) {
        Long userId = BaseContext.getCurrentId();
        if (userId == null) {
            return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR);
        }
        return ResultUtils.success(chatSessionService.listMessages(sessionId, userId));
    }

    @Operation(summary = "deleteSession", description = "删除会话及其全部消息")
    @DeleteMapping("/delete")
    public BaseResponse<String> deleteSession(
            @RequestParam("sessionId") Long sessionId) {
        Long userId = BaseContext.getCurrentId();
        if (userId == null) {
            return ResultUtils.error(ErrorCode.NOT_LOGIN_ERROR);
        }
        chatSessionService.deleteSession(sessionId, userId);
        return ResultUtils.success("删除成功");
    }
}

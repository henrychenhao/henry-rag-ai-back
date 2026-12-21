package com.henry.rag.exception;

import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;

@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public BaseResponse<?> businessExceptionHandler(BusinessException e) {
        log.error("BusinessException", e);
        return ResultUtils.error(e.getCode(), e.getMessage());
    }


    /**
     * 原文件预览/下载等以 ResponseStatusException 表达 HTTP 状态的接口：保留原始 HTTP 状态码，
     * 前端才能区分 403 无权限与 404 不存在，而不是被统一包成 200 + 系统异常。
     */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<BaseResponse<?>> responseStatusExceptionHandler(ResponseStatusException e) {
        log.warn("请求被拒绝或资源不可用: status={}, reason={}", e.getStatusCode(), e.getReason());
        int code = e.getStatusCode().value() == 403 ? ErrorCode.NO_AUTH_ERROR.getCode()
                : e.getStatusCode().value() == 404 ? ErrorCode.NOT_FOUND_ERROR.getCode()
                : ErrorCode.SYSTEM_ERROR.getCode();
        String message = e.getReason() != null ? e.getReason() : e.getMessage();
        return ResponseEntity.status(e.getStatusCode())
                .body(ResultUtils.error(code, message));
    }

    @ExceptionHandler(RuntimeException.class)
    public BaseResponse<?> runtimeExceptionHandler(RuntimeException e) {
        log.error("RuntimeException", e);
        return ResultUtils.error(ErrorCode.SYSTEM_ERROR, e.getMessage());
    }


}
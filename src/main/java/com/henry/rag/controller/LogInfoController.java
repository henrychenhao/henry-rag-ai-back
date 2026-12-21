package com.henry.rag.controller;

import com.henry.rag.annotation.AdminOnly;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.entity.LogInfo;
import com.henry.rag.service.LogInfoService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

/**
 * @Title: LogInfoController
 * @Author Henry
 * @Package com.Henry.rag.controller
 * @description: 日志控制器
 */
@Tag(name = "LogInfoController", description = "日志控制器")
@Slf4j
@AdminOnly
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/log")
public class LogInfoController {
    @Autowired
    private LogInfoService logInfoService;

    @Operation(summary = "分页查询日志信息（带条件查询）")
    @GetMapping("/page")
    public BaseResponse<IPage<LogInfo>> getLogInfoPage(
            @RequestParam("page") int page,
            @RequestParam("size") int size,
            @RequestParam(value = "methodName", required = false) String methodName,
            @RequestParam(value = "className", required = false) String className,
            @RequestParam(value = "requestParams", required = false) String requestParams) {
        Page<LogInfo> pageParam = new Page<>(page, size);
        QueryWrapper<LogInfo> queryWrapper = new QueryWrapper<>();
        if (methodName != null) {
            queryWrapper.like("method_name", methodName);
        }
        if (className != null) {
            queryWrapper.like("class_name", className);
        }
        if (requestParams != null) {
            queryWrapper.like("request_params", requestParams);
        }
        Page<LogInfo> result = logInfoService.page(pageParam, queryWrapper);
        return ResultUtils.success(result);
    }

    @Operation(summary = "批量删除日志信息")
    @PostMapping("/batch")
    public BaseResponse deleteLogInfos() {
        boolean result = logInfoService.remove(null);
        if (result) {
            return ResultUtils.success("删除成功");
        } else {
            return ResultUtils.error("删除失败");
        }
    }
}

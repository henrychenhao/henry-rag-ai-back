package com.henry.rag.controller;

import com.henry.rag.annotation.AdminOnly;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.pojo.dto.EvalCaseRequest;
import com.henry.rag.pojo.vo.EvalCaseVO;
import com.henry.rag.pojo.vo.EvalRunVO;
import com.henry.rag.pojo.vo.OnlineMetricsVO;
import com.henry.rag.service.QaLogService;
import com.henry.rag.service.RagEvalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * RAG 效果评估：评估集管理、异步评估运行与线上质量指标。
 */
@Tag(name = "EvalController", description = "RAG 效果评估与线上指标接口")
@Slf4j
@AdminOnly
@RestController
@RequiredArgsConstructor
@RequestMapping(ApplicationConstant.API_VERSION + "/eval")
public class EvalController {

    private final RagEvalService ragEvalService;
    private final QaLogService qaLogService;

    @Operation(summary = "listEvalCases", description = "查询评估集用例列表")
    @GetMapping("/cases")
    public BaseResponse<List<EvalCaseVO>> listCases() {
        return ResultUtils.success(ragEvalService.listCases());
    }

    @Operation(summary = "saveEvalCase", description = "新增或编辑评估用例")
    @PostMapping("/case")
    public BaseResponse<EvalCaseVO> saveCase(@RequestBody EvalCaseRequest request) {
        try {
            return ResultUtils.success(ragEvalService.saveCase(request));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "deleteEvalCase", description = "删除评估用例")
    @DeleteMapping("/case")
    public BaseResponse<String> deleteCase(@RequestParam("id") Long id) {
        try {
            ragEvalService.deleteCase(id);
            return ResultUtils.success("评估用例已删除");
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "startEvalRun", description = "启动一次异步评估（立即返回运行记录，轮询 /eval/run 获取进度与结果）")
    @PostMapping("/run")
    public BaseResponse<EvalRunVO> startRun() {
        try {
            return ResultUtils.success(ragEvalService.startRun("manual"));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultUtils.error(ErrorCode.OPERATION_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "listEvalRuns", description = "查询评估运行历史（不含逐题明细）")
    @GetMapping("/runs")
    public BaseResponse<List<EvalRunVO>> listRuns(@RequestParam(defaultValue = "10") Integer limit) {
        return ResultUtils.success(ragEvalService.listRuns(limit == null ? 10 : limit));
    }

    @Operation(summary = "getEvalRun", description = "查询单次评估运行详情（含逐题结果）")
    @GetMapping("/run")
    public BaseResponse<EvalRunVO> getRun(@RequestParam("id") Long id) {
        try {
            return ResultUtils.success(ragEvalService.getRun(id));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "onlineMetrics", description = "线上问答质量指标：无引用回答率、校验告警率、拒答率、点赞率与平均耗时")
    @GetMapping("/online")
    public BaseResponse<OnlineMetricsVO> onlineMetrics(@RequestParam(defaultValue = "7") Integer days) {
        return ResultUtils.success(qaLogService.metrics(days == null ? 7 : days));
    }
}

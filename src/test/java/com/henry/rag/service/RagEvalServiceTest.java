package com.henry.rag.service;

import com.henry.rag.pojo.vo.EvalCaseResultVO;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

class RagEvalServiceTest {

    private static RagEvalService service() {
        return new RagEvalService(null, null, null, null, null);
    }

    private static EvalCaseResultVO result(boolean unanswerable, Double recall, Double precision,
                                           Double keyword, Boolean refusalCorrect, String grounding,
                                           Long latency) {
        return EvalCaseResultVO.builder()
                .unanswerable(unanswerable)
                .recall(recall)
                .precision(precision)
                .keywordHitRate(keyword)
                .refusalCorrect(refusalCorrect)
                .groundingStatus(grounding)
                .latencyMs(latency)
                .build();
    }

    @Test
    void aggregatesMetricsIgnoringNotApplicableCases() {
        List<EvalCaseResultVO> results = List.of(
                result(false, 1.0, 1.0, 1.0, true, "PASS", 1000L),
                result(false, 0.0, 0.5, 0.5, true, "WARN", 2000L),
                result(false, 1.0, 1.0, null, false, "SKIPPED", 3000L),
                result(true, null, null, null, true, null, 500L),
                result(true, null, null, null, false, null, 1500L));

        RagEvalService.Metrics metrics = service().aggregate(results);

        assertEquals(0.6667, metrics.sourceRecall(), 0.0001);
        assertEquals(0.8333, metrics.contextPrecision(), 0.0001);
        // 旧结果没有 unsupportedCount：只统计有 PASS/WARN 的可回答用例，PASS 记 1、WARN 记 0
        assertEquals(0.5, metrics.faithfulness(), 0.0001);
        assertNull(metrics.citationCoverage());
        // 5 题中 3 题拒答判定正确
        assertEquals(0.6, metrics.refusalAccuracy(), 0.0001);
        // 只有前两条有期望关键词：(1.0 + 0.5) / 2
        assertEquals(0.75, metrics.keywordHitRate(), 0.0001);
        assertEquals(1600.0, metrics.avgLatencyMs(), 0.0001);
    }

    @Test
    void citationOnlyWarnStillCountsAsGroundedAndCoverageIsSeparate() {
        List<EvalCaseResultVO> results = List.of(
                EvalCaseResultVO.builder().unanswerable(false).groundingStatus("PASS")
                        .unsupportedCount(0).citationCovered(true).refusalCorrect(true).build(),
                // 仅缺引用：忠实度记 1.0，但引用覆盖记 0.0
                EvalCaseResultVO.builder().unanswerable(false).groundingStatus("WARN")
                        .unsupportedCount(0).citationCovered(false).refusalCorrect(true).build(),
                // 存在无依据内容：忠实度记 0.0
                EvalCaseResultVO.builder().unanswerable(false).groundingStatus("WARN")
                        .unsupportedCount(1).citationCovered(true).refusalCorrect(true).build(),
                // 拒答题不参与忠实度与引用覆盖率
                EvalCaseResultVO.builder().unanswerable(true).groundingStatus("WARN")
                        .unsupportedCount(0).citationCovered(null).refusalCorrect(true).build());

        RagEvalService.Metrics metrics = service().aggregate(results);

        assertEquals(0.6667, metrics.faithfulness(), 0.0001);
        assertEquals(0.6667, metrics.citationCoverage(), 0.0001);
        assertEquals(1.0, metrics.refusalAccuracy(), 0.0001);
    }

    @Test
    void handlesEmptyAndNullMetrics() {
        RagEvalService.Metrics metrics = service().aggregate(List.of(
                result(false, null, null, null, true, null, 100L)));

        assertNull(metrics.sourceRecall());
        assertNull(metrics.contextPrecision());
        assertNull(metrics.faithfulness());
        assertNull(metrics.citationCoverage());
        assertNull(metrics.keywordHitRate());
        assertEquals(1.0, metrics.refusalAccuracy(), 0.0001);
        assertEquals(100.0, metrics.avgLatencyMs(), 0.0001);

        RagEvalService.Metrics empty = service().aggregate(List.of());
        assertNull(empty.sourceRecall());
        assertNull(empty.refusalAccuracy());
        assertNull(empty.avgLatencyMs());
        assertFalse(empty.sourceRecall() != null);
    }
}

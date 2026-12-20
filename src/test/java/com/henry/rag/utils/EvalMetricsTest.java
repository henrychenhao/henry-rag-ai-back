package com.henry.rag.utils;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvalMetricsTest {

    @Test
    void detectsRefusalAnswers() {
        assertTrue(EvalMetrics.isRefusal("知识库中暂未检索到与这个问题相关的内容。"));
        assertTrue(EvalMetrics.isRefusal("在所选文档「规章制度」中未检索到与这个问题相关的内容"));
        assertTrue(EvalMetrics.isRefusal("资料中未提及相关报销流程。"));
        assertFalse(EvalMetrics.isRefusal("迟到、早退一次罚款5元 [1]。"));
        assertFalse(EvalMetrics.isRefusal(""));
        assertFalse(EvalMetrics.isRefusal(null));
    }

    @Test
    void detectsInlineCitations() {
        assertTrue(EvalMetrics.hasCitation("迟到一次罚款5元[1]。"));
        assertTrue(EvalMetrics.hasCitation("规定见 [2][3]。"));
        assertFalse(EvalMetrics.hasCitation("迟到一次罚款5元。"));
        assertFalse(EvalMetrics.hasCitation("没有引用"));
    }

    @Test
    void matchesKeywordsIgnoringCaseSpaceAndFullWidth() {
        assertTrue(EvalMetrics.containsKeyword("梁梓鑫属于一（1）班[1]。", "一(1)班"));
        assertTrue(EvalMetrics.containsKeyword("罚款 50 元", "50"));
        assertTrue(EvalMetrics.containsKeyword("Found in ABC", "abc"));
        assertFalse(EvalMetrics.containsKeyword("迟到罚款5元", "50"));
        assertFalse(EvalMetrics.containsKeyword(null, "5"));
    }
}

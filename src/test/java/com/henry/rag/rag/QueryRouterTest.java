package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryRouterTest {

    private static final List<String> FILES = List.of(
            "xx市xx学校25年秋一年级分班.pdf",
            "企业办公室规章制度.doc");

    @Test
    void structuredIntentDetectsCountAndStatQuestions() {
        assertTrue(QueryRouter.isStructuredIntent("一年级一班有多少人？"));
        assertTrue(QueryRouter.isStructuredIntent("刘星月在几班"));
        assertTrue(QueryRouter.isStructuredIntent("每个班人数统计一下"));
        assertTrue(QueryRouter.isStructuredIntent("一年级哪个班人数最多"));
        assertFalse(QueryRouter.isStructuredIntent("公司考勤制度是怎么规定的？"));
    }

    @Test
    void weakSignalDoesNotOverrideTextQaIntent() {
        // 「名单」出现在制度/处置类问题里时不应当成结构化查询
        assertFalse(QueryRouter.isStructuredIntent("如果把客户名单交给别的公司会怎么样？"));
        assertFalse(QueryRouter.isStructuredIntent("客户名单能对外透露吗"));
        assertFalse(QueryRouter.isStructuredIntent("工作期间把员工名单发出去会受什么处罚"));
        // 真正查名单数据时仍走结构化查询
        assertTrue(QueryRouter.isStructuredIntent("一（1）班学生名单"));
        assertTrue(QueryRouter.isStructuredIntent("列出所有学生的名单"));
        assertTrue(QueryRouter.isStructuredIntent("一（1）班有哪些人"));
        // 带「多少」但属于制度/处置类文本问答的，也不进 SQL
        assertFalse(QueryRouter.isStructuredIntent("迟到一次罚款多少元"));
        assertFalse(QueryRouter.isStructuredIntent("公司规定迟到罚款多少钱"));
        assertFalse(QueryRouter.isStructuredIntent("出差住宿标准是多少？"));
        // 真正的数据统计类问题即使提及「请假」等数据对象也应走 SQL
        assertTrue(QueryRouter.isStructuredIntent("一年级有多少人请假"));
        assertTrue(QueryRouter.isStructuredIntent("迟到一次多少钱的数据统计口径"));
    }

    @Test
    void summaryIntentDetectsGlobalSummaryQuestions() {
        assertTrue(QueryRouter.isSummaryIntent("总结企业办公室规章制度的主要内容"));
        assertTrue(QueryRouter.isSummaryIntent("帮我梳理所有规定"));
        assertTrue(QueryRouter.isSummaryIntent("规章制度一共有多少条"));
        assertFalse(QueryRouter.isSummaryIntent("刘星月在几班"));
        assertFalse(QueryRouter.isSummaryIntent("公司考勤制度是怎么规定的？"));
    }

    @Test
    void autoScopeLocatesRosterBySharedWords() {
        List<String> scope = QueryRouter.detectAutoScope("一年级一班有多少人？", FILES);
        assertEquals(List.of("xx市xx学校25年秋一年级分班.pdf"), scope);
    }

    @Test
    void autoScopeLocatesRegulationDoc() {
        List<String> scope = QueryRouter.detectAutoScope("公司的规章制度里请假怎么规定", FILES);
        assertEquals(List.of("企业办公室规章制度.doc"), scope);
    }

    @Test
    void autoScopeReturnsEmptyWhenNoCommonWords() {
        assertTrue(QueryRouter.detectAutoScope("你好", FILES).isEmpty());
        assertTrue(QueryRouter.detectAutoScope("今天天气怎么样", FILES).isEmpty());
    }

    @Test
    void longestCommonSubstringWorks() {
        assertEquals(4, QueryRouter.longestCommonSubstring("公司的规章制度", "企业办公室规章制度"));
        assertEquals(3, QueryRouter.longestCommonSubstring("一年级一班有多少人", "25年秋一年级分班"));
        assertEquals(0, QueryRouter.longestCommonSubstring("abc", "def"));
        assertEquals(3, QueryRouter.longestCommonSubstring("abcdef", "zzcdezz"));
    }
}

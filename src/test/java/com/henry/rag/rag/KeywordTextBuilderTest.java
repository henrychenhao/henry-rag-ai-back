package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 关键词全文检索查询构造与覆盖率计算测试。
 */
class KeywordTextBuilderTest {

    @Test
    void queryTerms_filtersStopWordsAndDedupes() {
        List<String> terms = KeywordTextBuilder.queryTerms("请问迟到罚款多少钱？");
        assertTrue(terms.contains("迟到"));
        assertTrue(terms.contains("罚款"));
        assertFalse(terms.contains("请问"));
        assertFalse(terms.contains("多少"));
    }

    @Test
    void queryTerms_blankReturnsEmpty() {
        assertTrue(KeywordTextBuilder.queryTerms(null).isEmpty());
        assertTrue(KeywordTextBuilder.queryTerms("   ").isEmpty());
    }

    @Test
    void buildQueryText_appendsSynonyms() {
        String text = KeywordTextBuilder.buildQueryText("迟到罚款多少钱");
        assertTrue(text.contains("迟到"));
        assertTrue(text.contains("罚款"));
        // 「迟到」同义词：晚到 / 来晚；「罚款」同义词：扣钱 / 处罚
        assertTrue(text.contains("晚到"));
        assertTrue(text.contains("扣钱"));
        assertTrue(text.contains("处罚"));
    }

    @Test
    void buildQueryText_skipsCompoundSynonymsToAvoidServerSubwordNoise() {
        // 「图纸」的复合同义词（方案图 / 设计图 / 图纸文件）在服务端会被切成「方案」「图」「文件」等通用词，
        // 容易在无关文档上命中，因此只扩展 2 字原子同义词
        String text = KeywordTextBuilder.buildQueryText("图纸可以随便打印吗？");
        assertTrue(text.contains("图纸"));
        assertFalse(text.contains("方案图"));
        assertFalse(text.contains("设计图"));
        assertFalse(text.contains("图纸文件"));
    }

    @Test
    void buildQueryText_withoutTermsReturnsOriginalQuery() {
        String text = KeywordTextBuilder.buildQueryText("的了吗");
        assertFalse(text.isBlank());
    }

    @Test
    void coverage_countsExtendedSynonymHits() {
        List<String> queryTerms = KeywordTextBuilder.queryTerms("迟到");
        KeywordTextBuilder.Coverage coverage = KeywordTextBuilder.coverage(
                queryTerms, "职员不得迟到和早退，迟到、早退一次罚款5元。");
        assertEquals(1.0, coverage.ratio(), 1e-6);
        assertEquals(1, coverage.matched());
        assertTrue(coverage.meets(0.5));

        // 分词差异：查询词「玩游戏」，文档写「打游戏」，凭同义词规则视为命中
        KeywordTextBuilder.Coverage viaSynonym = KeywordTextBuilder.coverage(
                List.of("玩游戏"), "职员上班时间不得打游戏，发现一次罚款20元。");
        assertTrue(viaSynonym.matched() >= 1);
    }

    @Test
    void vocabularyCoverage_gateMatchesOldBm25Semantics() {
        List<String> terms = KeywordTextBuilder.queryTerms("迟到罚款多少钱");
        // 词表只需包含查询词或其同义词之一即视为该词项被覆盖
        KeywordTextBuilder.Coverage covered = KeywordTextBuilder.vocabularyCoverage(
                terms, List.of("迟到", "罚款", "公司", "职员"));
        // 问句词项 [迟到, 罚款, 多少钱]，词表命中 迟到 / 罚款 → 2/3 覆盖，达到 0.5 门槛
        assertEquals(2.0 / 3, covered.ratio(), 1e-6);
        assertTrue(covered.meets(0.5));
        assertEquals(1.0, KeywordTextBuilder.vocabularyCoverage(
                List.of("迟到", "罚款"), List.of("迟到", "罚款", "公司")).ratio(), 1e-6);

        KeywordTextBuilder.Coverage partial = KeywordTextBuilder.vocabularyCoverage(
                List.of("迟到", "图纸", "火星车"), List.of("迟到", "公司"));
        assertEquals(1.0 / 3, partial.ratio(), 1e-6);
        assertFalse(partial.meets(0.5));

        KeywordTextBuilder.Coverage none = KeywordTextBuilder.vocabularyCoverage(
                List.of("火星车"), List.of("迟到", "公司"));
        assertEquals(0.0, none.ratio(), 1e-6);
        assertFalse(none.meets(0.0));
    }

    @Test
    void coverage_rejectsLowOverlapDocuments() {
        List<String> queryTerms = KeywordTextBuilder.queryTerms("钟斯宸在哪个班");
        KeywordTextBuilder.Coverage coverage = KeywordTextBuilder.coverage(
                queryTerms, "9.职员上班区间不得上网聊天、下载文件、看电影、玩游戏，发现一次罚款20元。");
        assertTrue(coverage.total() >= 2);
        assertFalse(coverage.meets(0.5));
    }

    @Test
    void coverage_blankDocIsZero() {
        KeywordTextBuilder.Coverage coverage = KeywordTextBuilder.coverage(List.of("迟到"), "");
        assertEquals(0.0, coverage.ratio(), 1e-6);
        assertFalse(coverage.meets(0.0));
    }
}

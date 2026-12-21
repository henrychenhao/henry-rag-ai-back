package com.henry.rag.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelevanceFilterTest {

    private static Document doc(String id, String text, Double score) {
        Document.Builder builder = Document.builder().id(id).text(text);
        if (score != null) {
            builder.score(score);
        }
        return builder.build();
    }

    @Test
    void dropsLowScoreNoiseForAttendanceQuery() {
        // 复现线上问题：问考勤制度，召回 3 条考勤分片（0.58/0.49/0.45）与 2 条分班表噪声（0.16/0.15）
        List<Document> docs = List.of(
                doc("1", "办公室规章制度……", 0.58),
                doc("2", "迟到早退罚款……", 0.49),
                doc("3", "工作时间不得离岗……", 0.45),
                doc("4", "一（3）班李指月……", 0.16),
                doc("5", "一（1）班李辰晞……", 0.15));
        List<Document> kept = RelevanceFilter.filter(docs);
        assertEquals(3, kept.size());
        assertTrue(kept.stream().map(Document::getId).toList().containsAll(List.of("1", "2", "3")));
    }

    @Test
    void keepsOnlyChunksAboveRelativeCutoff() {
        List<Document> docs = List.of(
                doc("1", "甲", 0.80),
                doc("2", "乙", 0.50),
                doc("3", "丙", 0.30),
                doc("4", "丁", 0.42));
        // cutoff = max(0.20, 0.80 * 0.55 = 0.44) -> 保留 0.80 / 0.50
        List<Document> kept = RelevanceFilter.filter(docs);
        assertEquals(List.of("1", "2"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void returnsEmptyWhenAllBelowAbsoluteFloor() {
        List<Document> docs = List.of(
                doc("1", "无关内容一", 0.18),
                doc("2", "无关内容二", 0.12));
        assertTrue(RelevanceFilter.filter(docs).isEmpty());
    }

    @Test
    void capsResultCount() {
        List<Document> docs = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            docs.add(doc(String.valueOf(i), "内容" + i, 0.8 - i * 0.01));
        }
        assertEquals(RelevanceFilter.MAX_RESULTS, RelevanceFilter.filter(docs).size());
    }

    @Test
    void keepsOrderAndSkipsBlankText() {
        List<Document> docs = List.of(
                doc("1", "  ", 0.9),
                doc("2", "有效内容", 0.7),
                doc("3", "另一段", 0.6));
        List<Document> kept = RelevanceFilter.filter(docs);
        assertEquals(List.of("2", "3"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void handlesMissingScoresAndNullInput() {
        assertTrue(RelevanceFilter.filter(null).isEmpty());
        List<Document> docs = List.of(doc("1", "内容一", null), doc("2", "内容二", null));
        assertEquals(2, RelevanceFilter.filter(docs).size());
    }

    private static Document docWithRerank(String id, String text, double rerankScore, Double vectorScore) {
        Document.Builder builder = Document.builder()
                .id(id)
                .text(text)
                .metadata(java.util.Map.of(DocumentReranker.METADATA_RERANK_SCORE, rerankScore));
        if (vectorScore != null) {
            builder.score(vectorScore);
        }
        return builder.build();
    }

    @Test
    void afterRerankKeepsDocsByRelativeRerankScore() {
        // 精排分尺度与向量分不同：0.12 的向量分也能进入精排；按精排分相对阈值裁剪
        List<Document> docs = List.of(
                docWithRerank("1", "迟到早退罚款", 0.90, 0.31),
                docWithRerank("2", "考勤制度", 0.50, 0.22),
                docWithRerank("3", "分班表", 0.40, 0.12),
                docWithRerank("4", "无关内容", 0.05, 0.05));
        // cutoff = 0.90 * 0.5 = 0.45 -> 保留 0.90 / 0.50
        List<Document> kept = RelevanceFilter.filterAfterRerank(docs);
        assertEquals(List.of("1", "2"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void afterRerankTightensCutoffWhenTopScoreIsLow() {
        // 复现制度文档问答：top=0.188 时，POC 噪声分片 0.096 刚好超过 0.5 倍阈值（0.094）被误放进来
        List<Document> docs = List.of(
                docWithRerank("1", "作废文件图纸条款", 0.188, 0.17),
                docWithRerank("2", "制度其他条款", 0.142, 0.16),
                docWithRerank("3", "制度另一些条款", 0.129, 0.14),
                docWithRerank("4", "POC 测试方案表格", 0.096, 0.21));
        // 低置信收紧后 cutoff = max(0.188*0.5, min(0.12, 0.188*0.75)) = 0.12
        List<Document> kept = RelevanceFilter.filterAfterRerank(docs);
        assertEquals(List.of("1", "2", "3"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void afterRerankKeepsHighConfidenceMultiSource() {
        // 精排最高分较高时保持原 0.5 倍阈值，不误伤多来源候选
        List<Document> docs = List.of(
                docWithRerank("1", "制度条款", 0.62, 0.3),
                docWithRerank("2", "另一文档表格", 0.34, 0.25),
                docWithRerank("3", "无关内容", 0.20, 0.2));
        List<Document> kept = RelevanceFilter.filterAfterRerank(docs);
        assertEquals(List.of("1", "2"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void afterRerankFallsBackToVectorFilterWithoutRerankScores() {
        List<Document> docs = List.of(
                doc("1", "考勤制度", 0.58),
                doc("2", "迟到罚款", 0.49),
                doc("3", "分班表", 0.16));
        List<Document> kept = RelevanceFilter.filterAfterRerank(docs);
        assertEquals(List.of("1", "2"), kept.stream().map(Document::getId).toList());
    }

    @Test
    void afterRerankCapsAtRerankMaxResults() {
        List<Document> docs = new ArrayList<>();
        for (int i = 0; i < 15; i++) {
            docs.add(docWithRerank(String.valueOf(i), "内容" + i, 0.9 - i * 0.01, 0.5));
        }
        assertEquals(RelevanceFilter.RERANK_MAX_RESULTS, RelevanceFilter.filterAfterRerank(docs).size());
    }

    @Test
    void afterRerankSkipsBlankAndKeepsOrder() {
        List<Document> docs = List.of(
                docWithRerank("1", "  ", 0.9, 0.5),
                docWithRerank("2", "有效内容", 0.8, 0.5),
                docWithRerank("3", "另一段", 0.7, 0.5));
        assertEquals(List.of("2", "3"),
                RelevanceFilter.filterAfterRerank(docs).stream().map(Document::getId).toList());
    }
}

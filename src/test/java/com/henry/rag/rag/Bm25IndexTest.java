package com.henry.rag.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class Bm25IndexTest {

    private static Map<String, List<String>> corpus() {
        Map<String, List<String>> docs = new LinkedHashMap<>();
        docs.put("rule", List.of("职员", "迟到", "早退", "一次", "罚款", "5", "元"));
        docs.put("game", List.of("职员", "上班", "玩游戏", "一次", "罚款", "20", "元"));
        docs.put("roster", List.of("一", "班", "梁梓鑫", "男", "一年级"));
        return docs;
    }

    @Test
    void ranksExactKeywordChunkFirst() {
        Bm25Index index = Bm25Index.fromTokens(corpus());
        List<Bm25Index.Hit> hits = index.search("迟到罚款多少", 5, 0.5);

        assertFalse(hits.isEmpty());
        assertEquals("rule", hits.get(0).id());
        assertTrue(hits.get(0).score() > 0);
        assertTrue(hits.get(0).matchedTerms() >= 2);
    }

    @Test
    void rejectsQueryWithLowTermCoverage() {
        Bm25Index index = Bm25Index.fromTokens(corpus());
        // 只有「罚款」命中，覆盖率不足，避免把无关问题也拉进上下文
        assertEquals(List.of(), index.search("年假补贴罚款怎么算", 5, 0.5));
    }

    @Test
    void respectsTopKAndEmptyQuery() {
        Bm25Index index = Bm25Index.fromTokens(corpus());
        assertEquals(1, index.search("职员罚款", 1, 0.0).size());
        assertEquals(List.of(), index.search("", 5, 0.0));
        assertEquals(List.of(), index.search("怎么多少请问", 5, 0.0));
        assertEquals(List.of(), Bm25Index.fromTokens(Map.of()).search("迟到", 5, 0.0));
    }

    @Test
    void tokenizesChineseWithIkAndFiltersStopWords() {
        List<String> tokens = ChineseTokenizer.tokenize("请问迟到罚款多少？");
        assertTrue(tokens.contains("迟到"));
        assertTrue(tokens.contains("罚款"));
        assertFalse(tokens.contains("请问"));
        assertFalse(tokens.contains("多少"));
    }

    @Test
    void expandsQueryTermsWithSynonymsForKeywordRecall() {
        Map<String, List<String>> docs = new LinkedHashMap<>();
        docs.put("fire", List.of("职员", "打架", "劝解", "不听", "辞退", "处理"));
        Bm25Index index = Bm25Index.fromTokens(docs);

        // 「开除」字面不在文档里，但同义词扩展后可以命中「辞退」分片
        List<Bm25Index.Hit> hits = index.search("开除", 5, 0.5);
        assertFalse(hits.isEmpty());
        assertEquals("fire", hits.get(0).id());
        assertTrue(hits.get(0).score() > 0);
    }

    @Test
    void synonymExpansionDoesNotBypassCoverageThreshold() {
        Map<String, List<String>> docs = new LinkedHashMap<>();
        docs.put("fire", List.of("职员", "打架", "辞退"));
        Bm25Index index = Bm25Index.fromTokens(docs);
        // 只有「开除」靠同义词覆盖，另一个无关词未覆盖，覆盖率 0.5 < 0.8 应被拒绝
        assertEquals(List.of(), index.search("开除天气", 5, 0.8));
    }

    @Test
    void buildsFromDocuments() {
        List<Document> docs = List.of(
                Document.builder().id("a").text("迟到早退一次罚款5元").build(),
                Document.builder().id("b").text("上班玩游戏一次罚款20元").build());
        Bm25Index index = Bm25Index.build(docs);
        assertEquals(2, index.size());
        assertEquals("a", index.search("迟到罚款", 5, 0.5).get(0).id());
        assertEquals("b", index.search("玩游戏罚款", 5, 0.5).get(0).id());
    }
}

package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SynonymExpanderTest {

    @Test
    void expandsColloquialTermsToDocumentTerms() {
        Set<String> extra = SynonymExpander.expand(List.of("来晚", "扣钱"));

        assertTrue(extra.contains("迟到"));
        assertTrue(extra.contains("罚款"));
        // 不把查询词自身算作扩展词
        assertFalse(extra.contains("来晚"));
        assertFalse(extra.contains("扣钱"));
    }

    @Test
    void expandsRegulationAndRosterSynonyms() {
        assertTrue(SynonymExpander.expand(List.of("开除")).contains("辞退"));
        assertTrue(SynonymExpander.expand(List.of("打游戏")).contains("玩游戏"));
        assertTrue(SynonymExpander.expand(List.of("客户名单")).contains("客户资料"));
        assertTrue(SynonymExpander.expand(List.of("客户资料")).contains("客户名单"));
    }

    @Test
    void unknownWordsProduceNoExpansion() {
        assertTrue(SynonymExpander.expand(List.of("天气", "今天")).isEmpty());
        assertTrue(SynonymExpander.expand(List.of()).isEmpty());
        assertTrue(SynonymExpander.expand(null).isEmpty());
    }

    @Test
    void anyMatchesChecksOriginalOrSynonyms() {
        assertTrue(SynonymExpander.anyMatches(Set.of("迟到", "罚款"), "来晚"));
        assertTrue(SynonymExpander.anyMatches(Set.of("迟到", "罚款"), "迟到"));
        assertFalse(SynonymExpander.anyMatches(Set.of("迟到", "罚款"), "报销"));
    }
}

package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroundingRulesTest {

    private static SourceReference ref(int index, String content) {
        return SourceReference.builder()
                .index(index)
                .type(SourceReference.TYPE_CHUNK)
                .fileName("考勤制度.txt")
                .snippet(content)
                .content(content)
                .build();
    }

    @Test
    void groundedAnswerProducesNoIssues() {
        SourceReference r1 = ref(1, "员工迟到 30 分钟以内扣款 50 元，超过 3 次按旷工处理。");

        List<GroundingIssue> issues = GroundingRules.check(
                "员工迟到 30 分钟以内扣款 50 元[1]。超过 3 次按旷工处理[1]。", List.of(r1));

        assertTrue(issues.isEmpty(), "有依据且有引用的回答不应报问题: " + issues);
    }

    @Test
    void flagsNumberNotPresentInSources() {
        SourceReference r1 = ref(1, "员工迟到 30 分钟以内扣款 50 元，超过 3 次按旷工处理。");

        List<GroundingIssue> issues = GroundingRules.check(
                "员工迟到 30 分钟以内扣款 80 元[1]。超过 3 次按旷工处理[1]。", List.of(r1));

        assertTrue(issues.stream().anyMatch(i -> GroundingIssue.TYPE_NUMBER.equals(i.getType())
                && i.getDetail().contains("80")));
    }

    @Test
    void numberBoundaryDoesNotFalselyMatchLongerNumber() {
        SourceReference r1 = ref(1, "本学年共有 500 名学生，其中女生 260 名。");

        List<GroundingIssue> issues = GroundingRules.check("本学年共有 50 名学生[1]。其中女生 260 名[1]。", List.of(r1));

        assertTrue(issues.stream().anyMatch(i -> GroundingIssue.TYPE_NUMBER.equals(i.getType())
                && i.getDetail().contains("50")));
        assertFalse(issues.stream().anyMatch(i -> i.getDetail().contains("260")));
    }

    @Test
    void flagsSubstantiveSentenceWithoutCitation() {
        SourceReference r1 = ref(1, "员工迟到 30 分钟以内扣款 50 元，超过 3 次按旷工处理。");

        List<GroundingIssue> issues = GroundingRules.check(
                "根据考勤制度，员工迟到 30 分钟以内扣款 50 元。", List.of(r1));

        assertTrue(issues.stream().anyMatch(i -> GroundingIssue.TYPE_CITATION.equals(i.getType())));
    }

    @Test
    void ignoresHeadingsTransitionsAndListMarkers() {
        assertTrue(GroundingRules.extractNumbers("1. 扣款 1,000 元[2]").contains("1000"));
        assertFalse(GroundingRules.extractNumbers("1. 扣款 1,000 元[2]").contains("1"));
        assertFalse(GroundingRules.extractNumbers("罚款 50 元[3]").contains("3"));
        assertFalse(GroundingRules.isSubstantive("### 一、考勤规定"));
        assertFalse(GroundingRules.isSubstantive("综上所述"));
        assertFalse(GroundingRules.isSubstantive("以下为具体规定："));
    }

    @Test
    void extractsCitationsAndStripsThem() {
        assertEquals(List.of(1, 3), GroundingRules.citedIndexes("规则见 [1]，补充见 [3][1]。"));
        assertEquals("扣款 50 元。", GroundingRules.stripCitations("扣款 50 元[1]。"));
        // Markdown 链接不当作引用
        assertTrue(GroundingRules.citedIndexes("详见 [链接](https://example.com)").isEmpty());
    }

    @Test
    void treatsFullWidthListMarkerAsListNumber() {
        // （1）（2）等全角序号不应被当成回答里的数字，更不应报「数字无依据」
        assertFalse(GroundingRules.extractNumbers("（1）完成公司工作任务，取得显著成绩").contains("1"));
        assertEquals(List.of("50"), GroundingRules.extractNumbers("（2）发现一次罚款50元"));
    }

    @Test
    void canDisableCitationRequirementForStructuredAnswers() {
        SourceReference r1 = ref(1, "员工迟到 30 分钟以内扣款 50 元。");

        List<GroundingIssue> strict = GroundingRules.check("迟到 30 分钟以内扣款 50 元。", List.of(r1), true);
        List<GroundingIssue> lenient = GroundingRules.check("迟到 30 分钟以内扣款 50 元。", List.of(r1), false);

        assertTrue(strict.stream().anyMatch(i -> GroundingIssue.TYPE_CITATION.equals(i.getType())));
        assertTrue(lenient.isEmpty());
    }

    @Test
    void refusalSentencesDoNotRequireCitation() {
        SourceReference r1 = ref(1, "员工迟到 30 分钟以内扣款 50 元，超过 3 次按旷工处理。");

        assertTrue(GroundingRules.check("知识库中未找到相关信息。", List.of(r1)).isEmpty());
        assertTrue(GroundingRules.check("在所选文档中未检索到与年假相关的规定。", List.of(r1)).isEmpty());
        // 真正的结论句仍要求引用
        assertFalse(GroundingRules.check("员工迟到 30 分钟以内扣款 50 元。", List.of(r1)).isEmpty());
    }

    @Test
    void normalizesFullWidthAndDecimalTokens() {
        assertEquals(List.of("50.5", "30"), GroundingRules.extractNumbers("比例为 50．50％[1]，共 30 人[1]"));
        assertTrue(GroundingRules.containsNumberToken(
                GroundingRules.normalizeForNumberMatch("总金额 1,200 元"), "1200"));
        assertFalse(GroundingRules.containsNumberToken(
                GroundingRules.normalizeForNumberMatch("比例 0.50"), "50"));
    }
}

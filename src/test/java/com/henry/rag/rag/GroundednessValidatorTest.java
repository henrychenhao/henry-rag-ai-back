package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroundednessValidatorTest {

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
    void passesGroundedAnswer() {
        GroundednessValidator validator = new GroundednessValidator(null, true, false, 2000);
        GroundingResult result = validator.validate("迟到怎么处理",
                "员工迟到 30 分钟以内扣款 50 元[1]。", List.of(ref(1, "员工迟到 30 分钟以内扣款 50 元。")));

        assertEquals(GroundingResult.STATUS_PASS, result.getStatus());
        assertEquals(0, result.getNumericIssueCount());
        assertEquals(0, result.getUncitedIssueCount());
        assertEquals(0, result.getClaimIssueCount());
        assertFalse(result.isLlmChecked());
        assertTrue(result.getSummary().contains("校验通过"));
    }

    @Test
    void warnsOnWrongNumberAndMissingCitation() {
        GroundednessValidator validator = new GroundednessValidator(null, true, false, 2000);
        GroundingResult result = validator.validate("迟到怎么处理",
                "根据制度，员工迟到 30 分钟以内扣款 80 元。", List.of(ref(1, "员工迟到 30 分钟以内扣款 50 元。")));

        assertEquals(GroundingResult.STATUS_WARN, result.getStatus());
        assertEquals(1, result.getNumericIssueCount());
        assertEquals(1, result.getUncitedIssueCount());
        assertTrue(result.getSummary().contains("数字"));
        assertTrue(result.getSummary().contains("未标注引用"));
        assertFalse(result.getIssues().isEmpty());
    }

    @Test
    void citationOnlyWarnCanBeIgnoredWhenCitationsNotRequired() {
        GroundednessValidator validator = new GroundednessValidator(null, true, false, 2000);
        List<SourceReference> refs = List.of(ref(1, "员工迟到 30 分钟以内扣款 50 元。"));

        GroundingResult strict = validator.validate("迟到怎么处理",
                "员工迟到 30 分钟以内扣款 50 元。", refs, true);
        GroundingResult lenient = validator.validate("迟到怎么处理",
                "员工迟到 30 分钟以内扣款 50 元。", refs, false);

        assertEquals(GroundingResult.STATUS_WARN, strict.getStatus());
        assertEquals(1, strict.getUncitedIssueCount());
        assertEquals(0, strict.getNumericIssueCount());
        assertEquals(GroundingResult.STATUS_PASS, lenient.getStatus());
        assertEquals(0, lenient.getUncitedIssueCount());
    }

    @Test
    void skipsWhenDisabled() {
        GroundednessValidator validator = new GroundednessValidator(null, false, true, 2000);
        GroundingResult result = validator.validate("问题", "回答内容", List.of(ref(1, "回答内容")));

        assertEquals(GroundingResult.STATUS_SKIPPED, result.getStatus());
        assertFalse(result.isEnabled());
    }

    @Test
    void parsesLlmUnsupportedClaimsFromFencedJson() {
        String raw = "```json\n{\"unsupported\":[{\"claim\":\"迟到可免罚\",\"reason\":\"资料未提及\",\"sources\":[1]}]}\n```";

        List<GroundingIssue> issues = GroundednessValidator.parseLlmIssues(raw);

        assertEquals(1, issues.size());
        GroundingIssue issue = issues.get(0);
        assertEquals(GroundingIssue.TYPE_CLAIM, issue.getType());
        assertEquals("迟到可免罚", issue.getSentence());
        assertEquals("资料未提及", issue.getDetail());
        assertEquals(List.of(1), issue.getSources());
    }

    @Test
    void dropsLlmClaimOnRefusalSentence() {
        String raw = """
                {"unsupported":[
                  {"claim":"在所选文档中未找到相关信息。","reason":"资料未提及","sources":[]},
                  {"claim":"迟到可免罚","reason":"资料未提及免罚情形","sources":[1]}
                ]}
                """;

        List<GroundingIssue> issues = GroundednessValidator.parseLlmIssues(raw);

        assertEquals(1, issues.size());
        assertEquals("迟到可免罚", issues.get(0).getSentence());
    }

    @Test
    void refusalAnswerPassesValidation() {
        GroundednessValidator validator = new GroundednessValidator(null, true, false, 2000);
        GroundingResult result = validator.validate("员工结婚可以请婚假吗？",
                "在所选文档中未找到相关信息。", List.of(ref(1, "员工迟到 30 分钟以内扣款 50 元。")));

        assertEquals(GroundingResult.STATUS_PASS, result.getStatus());
        assertEquals(0, result.getUncitedIssueCount());
    }

    @Test
    void pureRefusalIsDetected() {
        assertTrue(GroundednessValidator.pureRefusal("在所选文档中未找到相关信息。"));
        assertTrue(GroundednessValidator.pureRefusal("知识库中未找到相关信息"));
        assertFalse(GroundednessValidator.pureRefusal("在所选文档中未找到相关信息。您可以补充制度文档。"));
        assertFalse(GroundednessValidator.pureRefusal("迟到一次罚款5元[1]。"));
        assertFalse(GroundednessValidator.pureRefusal(""));
    }

    @Test
    void detectsQuestionEchoClaims() {
        assertTrue(GroundednessValidator.isQuestionEcho("周末加班有加班费吗？", "周末加班有加班费吗？"));
        assertFalse(GroundednessValidator.isQuestionEcho("迟到可免罚", "迟到怎么处理"));
        assertFalse(GroundednessValidator.isQuestionEcho("", "迟到怎么处理"));
    }

    @Test
    void rejectsNonJsonLlmOutput() {
        assertThrows(IllegalStateException.class,
                () -> GroundednessValidator.parseLlmIssues("抱歉，我无法判断"));
    }

    @Test
    void dropsLlmFalsePositivesWithNonGapReason() {
        String raw = """
                {"unsupported":[
                  {"claim":"表述有错别字","reason":"属于原文引用，不构成事实错误","sources":[1]},
                  {"claim":"迟到可免罚","reason":"资料未提及免罚情形","sources":[1]}
                ]}
                """;

        List<GroundingIssue> issues = GroundednessValidator.parseLlmIssues(raw);

        assertEquals(1, issues.size());
        assertEquals("迟到可免罚", issues.get(0).getSentence());
    }
}

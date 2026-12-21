package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CitationBackfillerTest {

    private static SourceReference ref(int index, String content) {
        return SourceReference.builder()
                .index(index)
                .type(SourceReference.TYPE_CHUNK)
                .fileName("企业办公室规章制度.doc")
                .snippet(content)
                .content(content)
                .build();
    }

    private static final String POLICY = "办公室规章制度："
            + "2.职员工作时间不得做私活，发现一次罚款50元。对于劝解不听者公司作辞退处理。"
            + "5.职员不得迟到和早退，迟到、早退一次罚款5元。"
            + "对于职员之间打架者，给予记过处分，对于劝解不听者公司作辞退处理。"
            + "（1）在完成公司工作、任务方面取得显著成绩和经济效益，做好本职工作的。";

    @Test
    void fillsMissingCitationBeforeTerminalPunctuation() {
        CitationBackfiller.Result result = CitationBackfiller.backfill(
                "员工之间打架将被给予记过处分，若劝解不听则作辞退处理 。",
                List.of(ref(1, POLICY)));

        assertTrue(result.changed());
        assertEquals(1, result.filled());
        assertEquals("员工之间打架将被给予记过处分，若劝解不听则作辞退处理[1]。", result.answer());
    }

    @Test
    void fillsEachClauseSplitBySemicolon() {
        CitationBackfiller.Result result = CitationBackfiller.backfill(
                "工作时间做私活，发现一次罚款50元；对于劝解不听者，公司作辞退处理。",
                List.of(ref(1, POLICY)));

        assertEquals(2, result.filled());
        assertEquals("工作时间做私活，发现一次罚款50元[1]；对于劝解不听者，公司作辞退处理[1]。", result.answer());
    }

    @Test
    void leavesExistingCitationUntouched() {
        String answer = "上班时间玩游戏，发现一次罚款20元[1]。";
        CitationBackfiller.Result result = CitationBackfiller.backfill(answer,
                List.of(ref(1, "职员上班时间玩游戏，发现一次罚款20元。")));

        assertFalse(result.changed());
        assertEquals(answer, result.answer());
    }

    @Test
    void skipsSentenceWithoutEnoughEvidence() {
        String answer = "公司计划明年在海外设立新的研发中心。";
        CitationBackfiller.Result result = CitationBackfiller.backfill(answer, List.of(ref(1, POLICY)));

        assertFalse(result.changed());
        assertEquals(answer, result.answer());
    }

    @Test
    void neverCitesSourceWhoseNumbersContradictSentence() {
        String answer = "工作时间做私活，发现一次罚款99元。";
        CitationBackfiller.Result result = CitationBackfiller.backfill(answer, List.of(ref(1, POLICY)));

        assertFalse(result.changed());
        assertEquals(answer, result.answer());
    }

    @Test
    void picksBestMatchingSourceAndIgnoresListNumbers() {
        SourceReference other = ref(2, "员工手册：加班需要提前一天在系统中提交申请并由主管审批。");
        CitationBackfiller.Result result = CitationBackfiller.backfill(
                "（1）在完成公司工作、任务方面取得显著成绩和经济效益，做好本职工作的",
                List.of(other, ref(1, POLICY)));

        assertTrue(result.changed());
        assertTrue(result.answer().endsWith("[1]"));
    }

    @Test
    void keepsBlankAndNullSafe() {
        assertEquals("", CitationBackfiller.backfill(null, List.of(ref(1, POLICY))).answer());
        assertEquals("你好", CitationBackfiller.backfill("你好", List.of()).answer());
    }
}

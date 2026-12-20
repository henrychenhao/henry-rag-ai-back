package com.henry.rag.utils;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VersionDiffUtilTest {

    @Test
    void identicalTextIgnoredBlankLinesAndWhitespace() {
        VersionDiffUtil.DiffResult result = VersionDiffUtil.diff(
                "第一行\r\n\r\n  第二行  \n", "第一行\n第二行");
        assertTrue(result.isIdentical());
        assertEquals(0, result.getAdded());
        assertEquals(0, result.getRemoved());
        assertEquals(2, result.getUnchanged());
        assertTrue(result.getLines().isEmpty());
    }

    @Test
    void detectsAddedAndRemovedLines() {
        VersionDiffUtil.DiffResult result = VersionDiffUtil.diff(
                "制度一\n制度二\n制度三", "制度一\n制度二改\n制度三\n制度四");
        assertFalse(result.isIdentical());
        assertEquals(2, result.getUnchanged());
        assertEquals(1, result.getRemoved());
        assertEquals(2, result.getAdded());
        assertTrue(result.getLines().stream().anyMatch(l -> "del".equals(l.getType()) && "制度二".equals(l.getText())));
        assertTrue(result.getLines().stream().anyMatch(l -> "add".equals(l.getType()) && "制度四".equals(l.getText())));
        assertEquals(2, result.getLines().get(1).getOldLine());
        assertEquals(2, result.getLines().get(2).getNewLine());
    }

    @Test
    void collapsesDistantEqualLinesIntoGap() {
        StringBuilder oldText = new StringBuilder();
        StringBuilder newText = new StringBuilder();
        for (int i = 1; i <= 20; i++) {
            oldText.append("行").append(i).append("\n");
            newText.append("行").append(i).append("\n");
        }
        oldText.append("旧结尾\n");
        newText.append("新结尾\n");

        VersionDiffUtil.DiffResult result = VersionDiffUtil.diff(oldText.toString(), newText.toString());

        List<VersionDiffUtil.DiffLine> lines = result.getLines();
        assertEquals(VersionDiffUtil.TYPE_GAP, lines.get(0).getType());
        assertTrue(lines.get(0).getText().contains("18"));
        assertTrue(lines.stream().anyMatch(l -> "del".equals(l.getType()) && "旧结尾".equals(l.getText())));
        assertTrue(lines.stream().anyMatch(l -> "add".equals(l.getType()) && "新结尾".equals(l.getText())));
        // 变更前保留 2 行上下文
        assertEquals(2, lines.stream().filter(l -> "equal".equals(l.getType())).count());
        assertEquals(20, result.getUnchanged());
        assertEquals(1, result.getRemoved());
        assertEquals(1, result.getAdded());
    }

    @Test
    void truncatesLongDocuments() {
        StringBuilder oldText = new StringBuilder();
        StringBuilder newText = new StringBuilder();
        for (int i = 0; i < 10; i++) {
            oldText.append("旧").append(i).append("\n");
            newText.append("新").append(i).append("\n");
        }
        VersionDiffUtil.DiffResult result = VersionDiffUtil.diff(oldText.toString(), newText.toString(), 5, 1);
        assertTrue(result.isTruncated());
        assertEquals(5, result.getRemoved());
        assertEquals(5, result.getAdded());
    }
}

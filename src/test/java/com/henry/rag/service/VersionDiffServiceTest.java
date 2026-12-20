package com.henry.rag.service;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.pojo.vo.VersionDiffVO;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class VersionDiffServiceTest {

    @Test
    void diffTextVersionsReturnsStatsAndLines() {
        SourceFileService sourceFileService = mock(SourceFileService.class);
        VersionDiffService service = new VersionDiffService(sourceFileService);

        AliOssFile from = AliOssFile.builder().id(1).fileName("制度.txt").version(1).chunkCount(2).build();
        AliOssFile to = AliOssFile.builder().id(2).fileName("制度.txt").version(2).chunkCount(3).build();
        when(sourceFileService.requireFile(1L)).thenReturn(from);
        when(sourceFileService.requireFile(2L)).thenReturn(to);
        when(sourceFileService.extOf("制度.txt")).thenReturn("txt");
        when(sourceFileService.loadBytes(from)).thenReturn("年假五天\n提前一天申请".getBytes(StandardCharsets.UTF_8));
        when(sourceFileService.loadBytes(to)).thenReturn("年假七天\n提前三天申请".getBytes(StandardCharsets.UTF_8));

        VersionDiffVO vo = service.diff(1L, 2L);

        assertEquals(1, vo.getFromVersion());
        assertEquals(2, vo.getToVersion());
        assertFalse(vo.isIdentical());
        assertEquals(2, vo.getRemoved());
        assertEquals(2, vo.getAdded());
        assertTrue(vo.getLines().size() >= 4);
    }

    @Test
    void identicalContentsReportedAsIdentical() {
        SourceFileService sourceFileService = mock(SourceFileService.class);
        VersionDiffService service = new VersionDiffService(sourceFileService);
        AliOssFile from = AliOssFile.builder().id(1).fileName("a.txt").build();
        AliOssFile to = AliOssFile.builder().id(2).fileName("a.txt").build();
        when(sourceFileService.requireFile(1L)).thenReturn(from);
        when(sourceFileService.requireFile(2L)).thenReturn(to);
        when(sourceFileService.extOf("a.txt")).thenReturn("txt");
        byte[] bytes = "相同内容".getBytes(StandardCharsets.UTF_8);
        when(sourceFileService.loadBytes(from)).thenReturn(bytes);
        when(sourceFileService.loadBytes(to)).thenReturn(bytes);

        VersionDiffVO vo = service.diff(1L, 2L);

        assertTrue(vo.isIdentical());
        assertEquals("两个版本的正文内容一致", vo.getMessage());
    }

    @Test
    void rejectsSameIdAndUnsupportedContent() {
        SourceFileService sourceFileService = mock(SourceFileService.class);
        VersionDiffService service = new VersionDiffService(sourceFileService);

        assertThrows(IllegalArgumentException.class, () -> service.diff(1L, 1L));
        assertThrows(IllegalArgumentException.class, () -> service.diff(null, 2L));
    }
}

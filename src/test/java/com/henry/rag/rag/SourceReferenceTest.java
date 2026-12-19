package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SourceReferenceTest {

    @Test
    void buildsChunkReferenceWithMetadata() {
        SourceReference ref = SourceReference.fromChunk(2, "分班.pdf", "123",
                7, "  一（1）班\n共有 53 人。  ", 0.8123);
        assertEquals(2, ref.getIndex());
        assertEquals(SourceReference.TYPE_CHUNK, ref.getType());
        assertEquals("分班.pdf", ref.getFileName());
        assertEquals("123", ref.getFileId());
        assertEquals(7, ref.getChunkIndex());
        assertEquals("一（1）班 共有 53 人。", ref.getSnippet());
        assertEquals("一（1）班\n共有 53 人。", ref.getContent());
        assertEquals(0.8123, ref.getScore());
    }

    @Test
    void truncatesLongContentButKeepsSnippetShort() {
        String text = "甲".repeat(3000);
        SourceReference ref = SourceReference.fromChunk(1, "a.txt", " ", null, text, null);
        assertNull(ref.getFileId());
        assertTrue(ref.getSnippet().length() <= 161);
        assertTrue(ref.getContent().length() <= 1501);
        assertTrue(ref.getContent().endsWith("…"));
    }

    @Test
    void handlesNullTextAndBlankFileName() {
        SourceReference ref = SourceReference.fromChunk(1, null, null, null, null, null);
        assertEquals("", ref.getSnippet());
        assertEquals("", ref.getContent());
        assertNull(ref.getFileId());
    }

    @Test
    void buildsStructuredReference() {
        SourceReference ref = SourceReference.fromStructured(3, "分班.pdf", "456", "一年级一班花名册", 53);
        assertEquals(3, ref.getIndex());
        assertEquals(SourceReference.TYPE_STRUCTURED, ref.getType());
        assertEquals("分班.pdf", ref.getFileName());
        assertEquals("456", ref.getFileId());
        assertEquals("一年级一班花名册", ref.getTable());
        assertEquals(53, ref.getRowCount());
        assertTrue(ref.getSnippet().contains("命中 53 行"));
        assertEquals(ref.getSnippet(), ref.getContent());
    }
}

package com.henry.rag.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 父分片上下文展开测试。
 */
class ParentContextExpanderTest {

    private static Document child(String id, int chunkIndex, String text, String parentContent,
                                  Integer parentIndex, Integer startChunk, String fileId) {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("chunkIndex", chunkIndex);
        metadata.put("fileId", fileId);
        if (parentContent != null) {
            metadata.put(ParentContextExpander.META_PARENT_CONTENT, parentContent);
        }
        if (parentIndex != null) {
            metadata.put(ParentContextExpander.META_PARENT_INDEX, parentIndex);
        }
        if (startChunk != null) {
            metadata.put(ParentContextExpander.META_PARENT_START_CHUNK, startChunk);
        }
        return Document.builder().id(id).text(text).metadata(metadata).score(0.9).build();
    }

    @Test
    void siblingsOfSameParent_collapseToParentContext() {
        String parent = "【文档：制度】\n5.迟到早退一次罚款5元。\n6.上班玩游戏一次罚款20元。";
        Document a = child("a", 1, "5.迟到早退一次罚款5元。", parent, 2, 1, "10");
        Document b = child("b", 2, "6.上班玩游戏一次罚款20元。", parent, 2, 1, "10");

        List<Document> expanded = ParentContextExpander.expand(List.of(a, b));

        assertEquals(1, expanded.size(), "同一父分片的多个子分片只保留一条");
        Document doc = expanded.get(0);
        assertEquals(parent, doc.getText());
        assertEquals(1, doc.getMetadata().get("chunkIndex"));
        assertEquals(1, doc.getMetadata().get(ParentContextExpander.META_EXPANDED_FROM_CHUNK));
        assertEquals(true, doc.getMetadata().get(ParentContextExpander.META_PARENT_EXPANDED));
        assertEquals(0.9, doc.getScore(), 1e-6);
    }

    @Test
    void differentParents_areKeptSeparately() {
        String p1 = "父分片一：迟到早退罚款5元。";
        String p2 = "父分片二：上班玩游戏罚款20元。";
        Document a = child("a", 0, "迟到早退罚款5元。", p1, 0, 0, "10");
        Document b = child("b", 2, "上班玩游戏罚款20元。", p2, 1, 2, "10");

        List<Document> expanded = ParentContextExpander.expand(List.of(a, b));
        assertEquals(2, expanded.size());
        assertEquals(p1, expanded.get(0).getText());
        assertEquals(p2, expanded.get(1).getText());
    }

    @Test
    void legacyChunksWithoutParentMetadata_areUnchanged() {
        Document legacy = child("a", 3, "原文分片内容。", null, null, null, "10");
        List<Document> expanded = ParentContextExpander.expand(List.of(legacy));
        assertEquals(1, expanded.size());
        assertEquals("原文分片内容。", expanded.get(0).getText());
        assertEquals(3, expanded.get(0).getMetadata().get("chunkIndex"));
        assertNull(expanded.get(0).getMetadata().get(ParentContextExpander.META_PARENT_EXPANDED));
    }

    @Test
    void shorterParentContent_fallsBackToChild() {
        Document doc = child("a", 1, "这是一段比父分片还长的命中子分片正文内容。", "父分片", 0, 0, "10");
        List<Document> expanded = ParentContextExpander.expand(List.of(doc));
        assertEquals(1, expanded.size());
        assertEquals("这是一段比父分片还长的命中子分片正文内容。", expanded.get(0).getText());
        assertEquals(1, expanded.get(0).getMetadata().get("chunkIndex"));
    }

    @Test
    void differentFilesWithSameParentIndex_doNotCollide() {
        String p1 = "文件一父分片内容较长一些的文本。";
        String p2 = "文件二父分片内容较长一些的文本。";
        Document a = child("a", 0, "文件一父分片内容较长一些的文本。", p1, 0, 0, "10");
        Document b = child("b", 0, "文件二父分片内容较长一些的文本。", p2, 0, 0, "11");
        List<Document> expanded = ParentContextExpander.expand(List.of(a, b));
        assertEquals(2, expanded.size());
    }

    @Test
    void emptyInput_returnsEmpty() {
        assertTrue(ParentContextExpander.expand(null).isEmpty());
        assertTrue(ParentContextExpander.expand(List.of()).isEmpty());
    }
}

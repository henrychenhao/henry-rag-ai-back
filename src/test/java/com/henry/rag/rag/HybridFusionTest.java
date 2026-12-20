package com.henry.rag.rag;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HybridFusionTest {

    private static Document doc(String id, Double score, Map<String, Object> extra) {
        Map<String, Object> meta = new HashMap<>();
        meta.put("fileName", id + ".txt");
        if (extra != null) {
            meta.putAll(extra);
        }
        return Document.builder().id(id).text("text-" + id).metadata(meta).score(score).build();
    }

    @Test
    void fusesByRrfAndDedupesSameChunk() {
        Document a = doc("a", 0.8, null);
        Document b = doc("b", 0.6, null);
        Document bKeyword = doc("b", null, Map.of("bm25Score", 2.5));
        Document c = doc("c", null, Map.of("bm25Score", 1.2));

        List<Document> fused = HybridFusion.fuse(List.of(a, b), List.of(bKeyword, c), 60);

        assertEquals(3, fused.size());
        assertEquals("b", fused.get(0).getId());
        assertEquals("hybrid", fused.get(0).getMetadata().get("retrievalSource"));
        assertEquals(0.6, fused.get(0).getScore());
        assertEquals(2.5, ((Number) fused.get(0).getMetadata().get("bm25Score")).doubleValue());
        assertEquals("a", fused.get(1).getId());
        assertEquals("vector", fused.get(1).getMetadata().get("retrievalSource"));
        assertEquals("c", fused.get(2).getId());
        assertEquals("keyword", fused.get(2).getMetadata().get("retrievalSource"));
        assertNull(fused.get(2).getScore());
        assertTrue(((Number) fused.get(0).getMetadata().get("rrfScore")).doubleValue()
                > ((Number) fused.get(1).getMetadata().get("rrfScore")).doubleValue());
    }

    @Test
    void handlesEmptyInputs() {
        assertEquals(List.of(), HybridFusion.fuse(List.of(), List.of(), 60));
        Document a = doc("a", 0.9, null);
        List<Document> onlyVector = HybridFusion.fuse(List.of(a), List.of(), 60);
        assertEquals(1, onlyVector.size());
        assertEquals("vector", onlyVector.get(0).getMetadata().get("retrievalSource"));
        List<Document> onlyKeyword = HybridFusion.fuse(null, List.of(doc("c", null, null)), 0);
        assertEquals(1, onlyKeyword.size());
        assertEquals("keyword", onlyKeyword.get(0).getMetadata().get("retrievalSource"));
    }
}

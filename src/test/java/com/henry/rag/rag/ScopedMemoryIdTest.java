package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ScopedMemoryIdTest {

    @Test
    void emptyScopeKeepsOriginalConversationId() {
        assertEquals("session-1", RagOrchestrator.scopedMemoryId("session-1", List.of()));
        assertEquals("session-1", RagOrchestrator.scopedMemoryId("session-1", null));
    }

    @Test
    void differentScopesGetDifferentMemoryIds() {
        String base = "session-1";
        String roster = RagOrchestrator.scopedMemoryId(base, List.of("分班.pdf"));
        String rules = RagOrchestrator.scopedMemoryId(base, List.of("规章制度.doc"));
        assertNotEquals(base, roster);
        assertNotEquals(base, rules);
        assertNotEquals(roster, rules);
    }

    @Test
    void scopeOrderDoesNotMatter() {
        assertEquals(
                RagOrchestrator.scopedMemoryId("session-1", List.of("a.pdf", "b.pdf")),
                RagOrchestrator.scopedMemoryId("session-1", List.of("b.pdf", "a.pdf")));
    }
}

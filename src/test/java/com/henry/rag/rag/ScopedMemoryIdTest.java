package com.henry.rag.rag;

import com.henry.rag.access.AccessScope;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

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
    void conversationBaseIsolatesUsersAndInvalidatesOnPermissionChange() {
        AccessScope admin = AccessScope.systemAdmin();
        assertEquals("session-1", RagOrchestrator.conversationBaseId("session-1", admin));

        AccessScope alice = new AccessScope(9L, false, Set.of("制度.doc"));
        AccessScope bob = new AccessScope(10L, false, Set.of("制度.doc"));
        String aliceBase = RagOrchestrator.conversationBaseId("session-1", alice);
        String bobBase = RagOrchestrator.conversationBaseId("session-1", bob);
        assertNotEquals("session-1", aliceBase);
        assertNotEquals(aliceBase, bobBase);

        // 权限回收（授权文档减少）后记忆前缀变化，旧范围记忆不可复用
        AccessScope aliceRevoked = new AccessScope(9L, false, Set.of());
        assertNotEquals(aliceBase, RagOrchestrator.conversationBaseId("session-1", aliceRevoked));
    }

    @Test
    void scopeOrderDoesNotMatter() {
        assertEquals(
                RagOrchestrator.scopedMemoryId("session-1", List.of("a.pdf", "b.pdf")),
                RagOrchestrator.scopedMemoryId("session-1", List.of("b.pdf", "a.pdf")));
    }
}

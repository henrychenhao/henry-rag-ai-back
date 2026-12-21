package com.henry.rag.access;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AccessScopeTest {

    @Test
    void adminScopeAllowsAnyDoc() {
        AccessScope scope = AccessScope.systemAdmin();
        assertTrue(scope.admin());
        assertFalse(scope.isEmpty());
        assertTrue(scope.canAccess("任意文档.docx"));
        assertTrue(scope.canAccess(null));
    }

    @Test
    void userScopeOnlyAllowsGrantedDocKeys() {
        AccessScope scope = new AccessScope(7L, false, Set.of("企业办公室规章制度.doc"));
        assertFalse(scope.isEmpty());
        assertTrue(scope.canAccess("企业办公室规章制度.doc"));
        assertFalse(scope.canAccess("xx市xx学校25年秋一年级分班.pdf"));
        assertFalse(scope.canAccess(null));
    }

    @Test
    void emptyUserScopeIsDetected() {
        AccessScope scope = new AccessScope(7L, false, Set.of());
        assertTrue(scope.isEmpty());
        assertFalse(scope.canAccess("任何文档"));
    }
}

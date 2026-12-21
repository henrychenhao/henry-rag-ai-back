package com.henry.rag.rag;

import com.henry.rag.access.AccessScope;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScopeFilterBuilderTest {

    @Test
    void docKeyFilterForVectorStore() {
        String filter = ScopeFilterBuilder.buildByDocKeys(new LinkedHashSet<>(List.of("a.doc", "b's.pdf")));
        assertEquals("docKey in ['a.doc', 'b\\'s.pdf']", filter);
    }

    @Test
    void nullScopeMeansUnrestricted() {
        assertNull(ScopeFilterBuilder.buildByDocKeys(null));
        assertNull(ScopeFilterBuilder.buildKeywordByDocKeys(null));
    }

    @Test
    void emptyScopeMustNeverDegenerateToUnrestricted() {
        // 空授权必须生成恒假过滤，不能返回 null（否则变成全库可见）
        assertEquals("docKey in ['__no_access__']", ScopeFilterBuilder.buildByDocKeys(Set.of()));
        assertEquals("doc_key in ['__no_access__']", ScopeFilterBuilder.buildKeywordByDocKeys(Set.of()));
    }

    @Test
    void keywordDocKeyFilterUsesTopLevelColumn() {
        String filter = ScopeFilterBuilder.buildKeywordByDocKeys(new LinkedHashSet<>(List.of("制度.doc")));
        assertEquals("doc_key in ['制度.doc']", filter);
    }

    @Test
    void legacyFileNameFilterUnchanged() {
        assertEquals("source in ['a.pdf']", ScopeFilterBuilder.build(List.of("a.pdf")));
        assertNull(ScopeFilterBuilder.build(List.of()));
    }

    @Test
    void queryRouterResolveScopeDocKeysFollowsAccessScope() {
        AccessScope admin = AccessScope.systemAdmin();
        assertNull(QueryRouter.resolveScopeDocKeys(List.of(), admin));
        assertEquals(Set.of("a.doc"), QueryRouter.resolveScopeDocKeys(List.of("A.DOC"), admin));

        AccessScope user = new AccessScope(1L, false, Set.of("a.doc", "b.doc"));
        assertEquals(Set.of("a.doc", "b.doc"), QueryRouter.resolveScopeDocKeys(List.of(), user));
        // 勾选超出授权范围的文档时只保留已授权部分
        assertEquals(Set.of("a.doc"), QueryRouter.resolveScopeDocKeys(List.of("a.doc", "c.doc"), user));
    }

    @Test
    void queryRouterFiltersStructuredTablesByScope() {
        var t1 = com.henry.rag.structured.StructuredTableMeta.builder().fileName("分班.pdf").displayName("分班表").build();
        var t2 = com.henry.rag.structured.StructuredTableMeta.builder().fileName("其他人.pdf").displayName("其他表").build();
        assertEquals(List.of(t1),
                QueryRouter.filterTables(Arrays.asList(t1, t2), Set.of("分班.pdf")));
        assertTrue(QueryRouter.filterTables(Arrays.asList(t1, t2), Set.of()).isEmpty());
        assertEquals(List.of(t1, t2), QueryRouter.filterTables(Arrays.asList(t1, t2), null));
    }
}

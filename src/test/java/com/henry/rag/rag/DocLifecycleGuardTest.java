package com.henry.rag.rag;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.utils.DocVersioning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;

import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.when;

/**
 * 检索结果失效过滤单测。
 */
@ExtendWith(MockitoExtension.class)
class DocLifecycleGuardTest {

    @Mock
    private AliOssFileMapper aliOssFileMapper;

    private DocLifecycleGuard guard;

    @BeforeEach
    void setUp() {
        guard = new DocLifecycleGuard(aliOssFileMapper);
    }

    private Document doc(String text, Map<String, Object> metadata) {
        return new Document(text, metadata);
    }

    @Test
    void filtersDocsByFileIdStatusAndExpiry() {
        Document superseded = doc("旧版本分片", Map.of("fileId", "1", "source", "制度.doc"));
        Document active = doc("生效版本分片", Map.of("fileId", "2", "source", "制度.doc"));
        Document expiredByDate = doc("已过期分片", Map.of("fileId", 3, "source", "价格表.csv"));
        Document unknownId = doc("历史无记录分片", Map.of("fileId", "99", "source", "历史.doc"));

        when(aliOssFileMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
                AliOssFile.builder().id(1).fileName("制度.doc").docStatus(DocVersioning.STATUS_SUPERSEDED).build(),
                AliOssFile.builder().id(2).fileName("制度.doc").docStatus(DocVersioning.STATUS_ACTIVE).build(),
                AliOssFile.builder().id(3).fileName("价格表.csv").docStatus(DocVersioning.STATUS_ACTIVE)
                        .effectiveTo(new Date(System.currentTimeMillis() - 60_000)).build()
        ));

        List<Document> result = guard.keepActive(List.of(superseded, active, expiredByDate, unknownId));

        assertEquals(List.of(active, unknownId), result);
    }

    @Test
    void filtersLegacyDocsWithoutFileIdBySourceWhenAllVersionsInactive() {
        Document legacyOld = doc("旧文件名分片", Map.of("source", "旧制度.pdf"));
        Document legacyKeep = doc("有生效版本分片", Map.of("source", "新制度.pdf"));

        when(aliOssFileMapper.selectList(any())).thenReturn(List.of(
                AliOssFile.builder().id(11).fileName("旧制度.pdf").docStatus(DocVersioning.STATUS_EXPIRED).build(),
                AliOssFile.builder().id(12).fileName("新制度.pdf").docStatus(DocVersioning.STATUS_SUPERSEDED).build(),
                AliOssFile.builder().id(13).fileName("新制度.pdf").docStatus(DocVersioning.STATUS_ACTIVE).build()
        ));

        List<Document> result = guard.keepActive(List.of(legacyOld, legacyKeep));

        assertEquals(List.of(legacyKeep), result);
    }

    @Test
    void returnsOriginalDocsWhenDatabaseFails() {
        Document doc = doc("任意分片", Map.of("fileId", "1"));
        when(aliOssFileMapper.selectBatchIds(anyCollection())).thenThrow(new RuntimeException("db down"));

        List<Document> result = guard.keepActive(List.of(doc));

        assertEquals(1, result.size());
        assertEquals(doc, result.get(0));
    }

    @Test
    void handlesEmptyInput() {
        assertTrue(guard.keepActive(null).isEmpty());
        assertTrue(guard.keepActive(List.of()).isEmpty());
    }
}

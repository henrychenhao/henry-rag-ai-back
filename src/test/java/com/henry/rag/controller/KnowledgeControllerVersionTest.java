package com.henry.rag.controller;

import com.henry.rag.chunking.ChunkRecommender;
import com.henry.rag.chunking.ChunkingOptions;
import com.henry.rag.chunking.ChunkingService;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.rag.HybridRetriever;
import com.henry.rag.service.AliOssFileService;
import com.henry.rag.service.KbLifecycleService;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 上传接口的同名资料版本替换流程单测。
 */
@ExtendWith(MockitoExtension.class)
class KnowledgeControllerVersionTest {

    @Mock
    private VectorStore vectorStore;
    @Mock
    private AliOssUtil aliOssUtil;
    @Mock
    private ChunkingService chunkingService;
    @Mock
    private ChunkRecommender chunkRecommender;
    @Mock
    private AliOssFileService aliOssFileService;
    @Mock
    private StructuredDataService structuredDataService;
    @Mock
    private KbLifecycleService kbLifecycleService;
    @Mock
    private HybridRetriever hybridRetriever;

    @InjectMocks
    private KnowledgeController controller;

    private final String fileName = "企业办公室规章制度.txt";
    private final String docKey = DocVersioning.docKey(fileName);

    @BeforeEach
    void setUpChunk() {
        Document chunk = new Document("制度正文", Map.of("source", fileName, "chunkIndex", 0));
        org.mockito.Mockito.lenient().when(chunkingService.split(anyList(), any(ChunkingOptions.class)))
                .thenReturn(List.of(chunk));
    }

    private MockMultipartFile file(String content) {
        return new MockMultipartFile("file", fileName, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    private void stubNewRecordSaved(int id) {
        doAnswer(inv -> {
            AliOssFile f = inv.getArgument(0);
            f.setId(id);
            return true;
        }).when(aliOssFileService).save(any(AliOssFile.class));
        org.mockito.Mockito.lenient().when(aliOssFileService.updateById(any(AliOssFile.class))).thenReturn(true);
        org.mockito.Mockito.lenient().when(aliOssUtil.upload(any(byte[].class), anyString()))
                .thenReturn("https://oss.example.com/new.txt");
    }

    @Test
    void firstUploadCreatesVersionOneWithDocKeyAndHash() {
        when(aliOssFileService.findLatestByDocKey(docKey)).thenReturn(null);
        stubNewRecordSaved(1001);

        BaseResponse response = controller.upload(List.of(file("制度 v1")), new ChunkingOptions());

        assertEquals(0, response.getCode());
        assertEquals("文件上传成功", response.getData());

        ArgumentCaptor<AliOssFile> saved = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileService).save(saved.capture());
        AliOssFile record = saved.getValue();
        assertEquals(docKey, record.getDocKey());
        assertEquals(1, record.getVersion());
        assertEquals(DocVersioning.STATUS_ACTIVE, record.getDocStatus());
        assertNull(record.getPrevVersionId());
        assertEquals(DocVersioning.sha256("制度 v1"), record.getContentHash());
        assertTrue(record.getEffectiveFrom() != null);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<Document>> vectors = ArgumentCaptor.forClass(List.class);
        verify(vectorStore).add(vectors.capture());
        Map<String, Object> metadata = vectors.getValue().get(0).getMetadata();
        assertEquals("1001", metadata.get("fileId"));
        assertEquals(docKey, metadata.get("docKey"));
        assertEquals(1, metadata.get("version"));
        assertEquals(DocVersioning.STATUS_ACTIVE, metadata.get("docStatus"));
        assertEquals(fileName, metadata.get("source"));

        verify(vectorStore, never()).delete(anyList());
        verify(structuredDataService).extractAndStore(eq(1001L), eq(fileName), anyString());
    }

    @Test
    void sameNameSameContentIsSkipped() {
        AliOssFile active = AliOssFile.builder()
                .id(1001).fileName(fileName).docKey(docKey).version(1)
                .docStatus(DocVersioning.STATUS_ACTIVE)
                .contentHash(DocVersioning.sha256("制度 v1"))
                .vectorId("[\"v1\"]")
                .build();
        when(aliOssFileService.findLatestByDocKey(docKey)).thenReturn(active);

        BaseResponse response = controller.upload(List.of(file("制度 v1")), new ChunkingOptions());

        assertEquals(0, response.getCode());
        assertTrue(String.valueOf(response.getData()).contains("内容未变化"));
        assertTrue(String.valueOf(response.getData()).contains("v1"));
        verify(aliOssFileService, never()).save(any(AliOssFile.class));
        verify(vectorStore, never()).add(anyList());
        verify(aliOssUtil, never()).upload(any(byte[].class), anyString());
        verify(structuredDataService, never()).extractAndStore(anyLong(), anyString(), anyString());
    }

    @Test
    void sameNameChangedContentCreatesNewVersionAndRetiresOld() {
        AliOssFile active = AliOssFile.builder()
                .id(1001).fileName(fileName).docKey(docKey).version(1)
                .docStatus(DocVersioning.STATUS_ACTIVE)
                .contentHash(DocVersioning.sha256("制度 v1"))
                .vectorId("[\"old-a\",\"old-b\"]")
                .url("https://oss.example.com/old.txt")
                .build();
        when(aliOssFileService.findLatestByDocKey(docKey)).thenReturn(active);
        stubNewRecordSaved(1002);

        BaseResponse response = controller.upload(List.of(file("制度 v2")), new ChunkingOptions());

        assertEquals(0, response.getCode());
        String message = String.valueOf(response.getData());
        assertTrue(message.contains("已更新为 v2"));
        assertTrue(message.contains("旧版本 v1 已下线"));

        ArgumentCaptor<AliOssFile> saved = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileService).save(saved.capture());
        assertEquals(2, saved.getValue().getVersion());
        assertEquals(1001, saved.getValue().getPrevVersionId());
        assertEquals(DocVersioning.sha256("制度 v2"), saved.getValue().getContentHash());

        ArgumentCaptor<AliOssFile> updated = ArgumentCaptor.forClass(AliOssFile.class);
        verify(aliOssFileService, org.mockito.Mockito.atLeast(2)).updateById(updated.capture());
        AliOssFile retired = updated.getAllValues().stream()
                .filter(f -> Integer.valueOf(1001).equals(f.getId()))
                .findFirst().orElseThrow();
        assertEquals(DocVersioning.STATUS_SUPERSEDED, retired.getDocStatus());

        verify(vectorStore).delete(List.of("old-a", "old-b"));
        verify(structuredDataService).deleteByFileId(1001L);
        verify(kbLifecycleService).closeNoticesForFile(1001L, DocLifecyclePolicy.ACTION_SUPERSEDED);
        verify(vectorStore).add(anyList());
        verify(aliOssUtil, never()).deleteOss(anyString());
    }

    @Test
    void failedNewVersionKeepsOldActiveAndCleansUpNewArtifacts() {
        AliOssFile active = AliOssFile.builder()
                .id(1001).fileName(fileName).docKey(docKey).version(1)
                .docStatus(DocVersioning.STATUS_ACTIVE)
                .contentHash(DocVersioning.sha256("制度 v1"))
                .vectorId("[\"old-a\"]")
                .url("https://oss.example.com/old.txt")
                .build();
        when(aliOssFileService.findLatestByDocKey(docKey)).thenReturn(active);
        stubNewRecordSaved(1002);
        doThrow(new RuntimeException("milvus down")).when(vectorStore).add(anyList());

        BaseResponse response = controller.upload(List.of(file("制度 v2")), new ChunkingOptions());

        assertNotEquals(0, response.getCode());
        assertTrue(String.valueOf(response.getMessage()).contains("向量化失败"));

        verify(aliOssFileService, never()).updateById(org.mockito.ArgumentMatchers.argThat(
                f -> f != null && Integer.valueOf(1001).equals(f.getId())));
        verify(structuredDataService, never()).deleteByFileId(1001L);
        verify(vectorStore, never()).delete(List.of("old-a"));
        verify(aliOssFileService).removeById(1002);
        verify(aliOssUtil).deleteOss("https://oss.example.com/new.txt");
        verify(structuredDataService).deleteByFileId(1002L);
        verify(kbLifecycleService, never()).closeNoticesForFile(anyLong(), anyString());
    }
}

package com.henry.rag.service;

import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.service.impl.AliOssFileServiceImpl;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.vectorstore.VectorStore;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AliOssFileServiceImplTest {

    @Mock
    private AliOssFileMapper aliOssFileMapper;
    @Mock
    private VectorStore vectorStore;
    @Mock
    private AliOssUtil aliOssUtil;
    @Mock
    private StructuredDataService structuredDataService;
    @Mock
    private KbLifecycleService kbLifecycleService;

    @InjectMocks
    private AliOssFileServiceImpl service;

    private static final long DAY = 24L * 60 * 60 * 1000;

    @BeforeEach
    void setUp() {
        // 构造函数注入的依赖由 @InjectMocks 填充，这里无额外初始化
    }

    @Test
    void deleteMovesFileToTrashWithoutCleaningArtifacts() {
        AliOssFile file = AliOssFile.builder().id(10).fileName("制度.doc").docKey("制度.doc").version(1)
                .docStatus(DocVersioning.STATUS_ACTIVE).vectorId("[\"v1\"]")
                .url("https://oss.example.com/old.doc").build();
        when(aliOssFileMapper.selectByIds(List.of(10L))).thenReturn(List.of(file));

        BaseResponse response = service.deleteFiles(List.of(10L));

        assertEquals(0, response.getCode());
        assertTrue(String.valueOf(response.getData()).contains("回收站"));
        verify(aliOssFileMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (AliOssFile f) -> DocVersioning.STATUS_DELETED.equals(f.getDocStatus())));
        verify(kbLifecycleService).closeNoticesForFile(10L, DocLifecyclePolicy.ACTION_DELETED);
        verify(vectorStore, never()).delete(anyList());
        verify(aliOssUtil, never()).deleteOss(anyString());
        verify(structuredDataService, never()).deleteByFileId(anyLong());
        verify(aliOssFileMapper, never()).deleteById(any(Integer.class));
    }

    @Test
    void deleteRejectsAlreadyDeletedFiles() {
        AliOssFile file = AliOssFile.builder().id(11).fileName("制度.doc")
                .docStatus(DocVersioning.STATUS_DELETED).build();
        when(aliOssFileMapper.selectByIds(List.of(11L))).thenReturn(List.of(file));

        BaseResponse response = service.deleteFiles(List.of(11L));

        assertEquals(ErrorCode.OPERATION_ERROR.getCode(), response.getCode());
        assertTrue(String.valueOf(response.getMessage()).contains("已在回收站"));
    }

    @Test
    void restoreLatestDeletedFileReactivatesAndResetsPastExpiry() {
        AliOssFile file = AliOssFile.builder().id(12).fileName("制度.doc").docKey("制度.doc").version(2)
                .docStatus(DocVersioning.STATUS_DELETED).effectiveTo(new java.util.Date(System.currentTimeMillis() - DAY)).build();
        when(aliOssFileMapper.selectByIds(List.of(12L))).thenReturn(List.of(file));
        when(aliOssFileMapper.selectList(any())).thenReturn(List.of(file));

        BaseResponse response = service.restoreFiles(List.of(12L));

        assertEquals(0, response.getCode());
        assertTrue(String.valueOf(response.getData()).contains("已恢复 1 份资料"));
        verify(aliOssFileMapper).updateById(org.mockito.ArgumentMatchers.argThat(
                (AliOssFile f) -> DocVersioning.STATUS_ACTIVE.equals(f.getDocStatus()) && f.getEffectiveTo() == null));
    }

    @Test
    void restoreSkipsHistoryVersionWhenNewerVersionExists() {
        AliOssFile old = AliOssFile.builder().id(13).fileName("制度.doc").docKey("制度.doc").version(1)
                .docStatus(DocVersioning.STATUS_DELETED).build();
        AliOssFile latest = AliOssFile.builder().id(14).fileName("制度.doc").docKey("制度.doc").version(2)
                .docStatus(DocVersioning.STATUS_ACTIVE).build();
        when(aliOssFileMapper.selectByIds(List.of(13L))).thenReturn(List.of(old));
        when(aliOssFileMapper.selectList(any())).thenReturn(List.of(latest, old));

        BaseResponse response = service.restoreFiles(List.of(13L));

        assertEquals(ErrorCode.OPERATION_ERROR.getCode(), response.getCode());
        verify(aliOssFileMapper, never()).updateById(any(AliOssFile.class));
    }

    @Test
    void purgeCleansVectorsOssStructuredNoticesAndRow() {
        AliOssFile file = AliOssFile.builder().id(15).fileName("制度.doc").docStatus(DocVersioning.STATUS_DELETED)
                .vectorId("[\"a\",\"b\"]").url("https://oss.example.com/x.doc").build();
        when(aliOssFileMapper.selectByIds(List.of(15L))).thenReturn(List.of(file));

        BaseResponse response = service.purgeFiles(List.of(15L));

        assertEquals(0, response.getCode());
        assertTrue(String.valueOf(response.getData()).contains("已彻底删除 1 份资料"));
        verify(vectorStore).delete(List.of("a", "b"));
        verify(aliOssUtil).deleteOss("https://oss.example.com/x.doc");
        verify(structuredDataService).deleteByFileId(15L);
        verify(kbLifecycleService).deleteNoticesForFile(15L);
        verify(aliOssFileMapper).deleteById(15);
    }

    @Test
    void purgeSkipsFilesNotInTrash() {
        AliOssFile file = AliOssFile.builder().id(16).fileName("制度.doc").docStatus(DocVersioning.STATUS_ACTIVE).build();
        when(aliOssFileMapper.selectByIds(List.of(16L))).thenReturn(List.of(file));

        BaseResponse response = service.purgeFiles(List.of(16L));

        assertEquals(ErrorCode.OPERATION_ERROR.getCode(), response.getCode());
        verify(vectorStore, never()).delete(anyList());
        verify(aliOssFileMapper, never()).deleteById(any(Integer.class));
    }

    @Test
    void listVersionsReturnsAllVersionsOrderedDesc() {
        AliOssFile v2 = AliOssFile.builder().id(22).fileName("制度.doc").docKey("制度.doc").version(2).build();
        AliOssFile v1 = AliOssFile.builder().id(21).fileName("制度.doc").docKey("制度.doc").version(1).build();
        when(aliOssFileMapper.selectById(22L)).thenReturn(v2);
        when(aliOssFileMapper.selectList(any())).thenReturn(List.of(v2, v1));

        List<AliOssFile> versions = service.listVersions(22L);

        assertEquals(2, versions.size());
        assertEquals(2, versions.get(0).getVersion());
        assertEquals(1, versions.get(1).getVersion());
    }

    @Test
    void listVersionsIncludesLegacyFileWithoutDocKey() {
        AliOssFile legacy = AliOssFile.builder().id(31).fileName("旧制度.doc").build();
        when(aliOssFileMapper.selectById(31L)).thenReturn(legacy);
        when(aliOssFileMapper.selectList(any())).thenReturn(List.of());

        List<AliOssFile> versions = service.listVersions(31L);

        assertEquals(1, versions.size());
        assertEquals(31, versions.get(0).getId());
        assertNull(versions.get(0).getDocKey());
    }
}

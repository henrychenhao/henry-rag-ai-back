package com.henry.rag.service;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原文件类型识别单测。
 */
class SourceFileServiceTest {

    private final SourceFileService service = new SourceFileService(null, null);

    @Test
    void extOfHandlesUpperCaseAndMissingExtension() {
        assertEquals("pdf", service.extOf("分班名单.PDF"));
        assertEquals("doc", service.extOf("企业办公室规章制度.doc"));
        assertEquals("", service.extOf("README"));
        assertEquals("", service.extOf("file."));
        assertEquals("", service.extOf(null));
    }

    @Test
    void mediaTypeOfMapsPreviewableTypes() {
        assertEquals(MediaType.APPLICATION_PDF, service.mediaTypeOf("a.pdf"));
        assertEquals(MediaType.IMAGE_PNG, service.mediaTypeOf("a.png"));
        MediaType txt = service.mediaTypeOf("a.txt");
        assertTrue(txt.toString().toLowerCase().contains("text/plain"));
        MediaType docx = service.mediaTypeOf("a.docx");
        assertTrue(docx.toString().contains("wordprocessingml"));
    }
}

package com.henry.rag.utils;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 资料版本标识工具单测。
 */
class DocVersioningTest {

    @Test
    void docKeyNormalizesCaseWhitespaceAndFullWidth() {
        String expected = "企业办公室 规章制度.doc";
        assertEquals(expected, DocVersioning.docKey(" 企业办公室 规章制度.DOC "));
        assertEquals(expected, DocVersioning.docKey("企业办公室\u3000规章制度.doc"));
        assertEquals(expected, DocVersioning.docKey("企业办公室  规章制度.doc"));
        assertEquals(expected, DocVersioning.docKey("C:\\docs\\企业办公室 规章制度.doc"));
        assertEquals(expected, DocVersioning.docKey("/tmp/a/企业办公室 规章制度.doc"));
    }

    @Test
    void docKeyStripsZeroWidthAndNormalizesNfkc() {
        assertEquals("制度.pdf", DocVersioning.docKey("制\u200B度.pdf"));
        assertEquals("report-q1.docx", DocVersioning.docKey("Ｒｅｐｏｒｔ－Ｑ１.docx"));
    }

    @Test
    void docKeyReturnsNullForBlankOrNull() {
        assertNull(DocVersioning.docKey(null));
        assertNull(DocVersioning.docKey("   "));
        assertNull(DocVersioning.docKey("\u3000\u200B"));
        assertNull(DocVersioning.docKey("path/"));
    }

    @Test
    void sha256IsStableAndContentSensitive() {
        String first = DocVersioning.sha256("考勤制度 v1");
        String second = DocVersioning.sha256("考勤制度 v1");
        String changed = DocVersioning.sha256("考勤制度 v2");
        assertEquals(64, first.length());
        assertEquals(first, second);
        assertNotEquals(first, changed);
        assertTrue(first.equals(first.toLowerCase(Locale.ROOT)));
        assertNull(DocVersioning.sha256((String) null));
    }
}

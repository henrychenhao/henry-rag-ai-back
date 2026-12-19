package com.henry.rag.structured;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StructuredExtractorTest {

    @Test
    void rosterExtractorHandlesRawAndPrefixedLinesWithDedup() {
        String text = """
                一（1）班
                姓名 身份证号 性别
                张三 360302********2522 女
                李四 360313********2022 男
                [一（1）班] 张三 360302********2522 女
                [一（1）班] 姓名 身份证号 性别
                [一（2）班] 王五 360302********2535 男
                [一（2）班] 赵六 360302********2536 女
                """;
        Optional<ExtractedTable> extracted = RosterExtractor.extract("测试花名册.pdf", text);
        assertTrue(extracted.isPresent());
        ExtractedTable table = extracted.get();
        assertEquals("roster", table.getKind());
        assertEquals(4, table.getRows().size());
        assertEquals(5, table.getColumns().size());
        assertEquals("一（1）班", table.getRows().get(0).get("class_name"));
        assertEquals("张三", table.getRows().get(0).get("student_name"));
        assertEquals("女", table.getRows().get(0).get("gender"));
        assertEquals("360302********2522", table.getRows().get(0).get("id_number"));
        assertEquals(1, table.getRows().get(0).get("seq"));
        assertEquals("一（2）班", table.getRows().get(2).get("class_name"));
        assertEquals("王五", table.getRows().get(2).get("student_name"));
        assertEquals(1, table.getRows().get(2).get("seq"));
        assertEquals(2, table.getRows().get(3).get("seq"));
    }

    @Test
    void rosterExtractorIgnoresRegularDocuments() {
        String text = "企业办公室规章制度\n1. 按时上下班，不得迟到早退。\n2. 请假需提前申请。";
        assertFalse(RosterExtractor.extract("企业办公室规章制度.doc", text).isPresent());
    }

    @Test
    void csvExtractorInfersColumnTypes() {
        String csv = "name,age,score\n张三,18,90.5\n李四,19,88\n";
        Optional<ExtractedTable> extracted = CsvTableExtractor.extract("成绩.csv", csv);
        assertTrue(extracted.isPresent());
        ExtractedTable table = extracted.get();
        assertEquals("csv", table.getKind());
        assertEquals(2, table.getRows().size());
        assertEquals("VARCHAR(255)", table.getColumns().get(0).getType());
        assertEquals("BIGINT", table.getColumns().get(1).getType());
        assertEquals("DECIMAL(20,6)", table.getColumns().get(2).getType());
        assertEquals("张三", table.getRows().get(0).get("col_1"));
        assertEquals("90.5", table.getRows().get(0).get("col_3"));
    }
}

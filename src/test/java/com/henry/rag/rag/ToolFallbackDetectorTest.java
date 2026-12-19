package com.henry.rag.rag;

import com.henry.rag.structured.StructuredColumn;
import com.henry.rag.structured.StructuredTableMeta;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class ToolFallbackDetectorTest {

    private static final List<StructuredTableMeta> ROSTER_TABLES = List.of(
            StructuredTableMeta.builder()
                    .tableName("kb_data_n360431615")
                    .displayName("xx市xx学校25年秋一年级分班 · 学生名单")
                    .fileName("xx市xx学校25年秋一年级分班.pdf")
                    .rowCount(838)
                    .columns(List.of(
                            StructuredColumn.builder()
                                    .name("class_name").type("VARCHAR(64)")
                                    .description("班级名称，例如 一（1）班")
                                    .samples(List.of("一（1）班", "一（2）班", "一（10）班"))
                                    .build(),
                            StructuredColumn.builder()
                                    .name("student_name").type("VARCHAR(64)")
                                    .description("学生姓名")
                                    .samples(List.of("李辰晞", "文思涵", "王俊麒"))
                                    .build(),
                            StructuredColumn.builder()
                                    .name("gender").type("VARCHAR(8)")
                                    .description("性别：男 / 女")
                                    .samples(List.of("男", "女"))
                                    .build(),
                            StructuredColumn.builder()
                                    .name("seq").type("INT")
                                    .description("班内序号")
                                    .samples(List.of("1", "2", "3"))
                                    .build()))
                    .build());

    @Test
    void matchesStudentNameSample() {
        String hint = ToolFallbackDetector.matchStructuredHint("李辰晞是男生还是女生？", ROSTER_TABLES);
        assertEquals("李辰晞", hint);
    }

    @Test
    void matchesClassNameIgnoringHalfWidthPunctuation() {
        String hint = ToolFallbackDetector.matchStructuredHint("一(1)班有哪些女生？", ROSTER_TABLES);
        // 问题里是半角括号，示例值是全角括号，归一化后仍应命中
        assertEquals("一（1）班", hint);
    }

    @Test
    void matchesFullWidthClassName() {
        String hint = ToolFallbackDetector.matchStructuredHint("一（1）班有哪些女生？", ROSTER_TABLES);
        assertEquals("一（1）班", hint);
    }

    @Test
    void matchesGenderQuestionByGenderColumn() {
        String hint = ToolFallbackDetector.matchStructuredHint("这个学校男生多吗", ROSTER_TABLES);
        assertNotNull(hint);
    }

    @Test
    void matchesColloquialQueryActionAndTarget() {
        String hint = ToolFallbackDetector.matchStructuredHint("查一下食堂在哪", ROSTER_TABLES);
        assertEquals("数据查询表述", hint);
    }

    @Test
    void policyQuestionsAreExcluded() {
        assertNull(ToolFallbackDetector.matchStructuredHint("公司考勤制度是怎么规定的？", ROSTER_TABLES));
        assertNull(ToolFallbackDetector.matchStructuredHint("一（1）班请假流程是什么？", ROSTER_TABLES));
        assertNull(ToolFallbackDetector.matchStructuredHint("总结企业办公室规章制度的主要内容", ROSTER_TABLES));
    }

    @Test
    void unrelatedQuestionDoesNotMatch() {
        assertNull(ToolFallbackDetector.matchStructuredHint("今天天气怎么样", ROSTER_TABLES));
        assertNull(ToolFallbackDetector.matchStructuredHint("你好", ROSTER_TABLES));
    }

    @Test
    void noTablesNeverMatches() {
        assertNull(ToolFallbackDetector.matchStructuredHint("李辰晞是男生还是女生？", List.of()));
        assertNull(ToolFallbackDetector.matchStructuredHint("查一下食堂在哪", null));
    }

    @Test
    void seqSamplesDoNotTrigger() {
        // seq 示例值是单字「1/2/3」，不能因为问题里有数字就被误判
        assertNull(ToolFallbackDetector.matchStructuredHint("2025年秋季学期安排", ROSTER_TABLES));
    }
}

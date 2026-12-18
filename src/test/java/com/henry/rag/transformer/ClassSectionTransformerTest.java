package com.henry.rag.transformer;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ClassSectionTransformer 单元测试：
 * 名单改写（happy path）、普通文档负对照（零副作用）、空文本边界、元数据保留。
 */
class ClassSectionTransformerTest {

    private final ClassSectionTransformer transformer = new ClassSectionTransformer();

    @Test
    void apply_rosterDocument_shouldPrefixLinesWithSection() {
        String raw = String.join("\n",
                "xx市xx学校分班表",
                "一（1）班",
                "姓名 身份证号 性别",
                "张三 360302********0011 男",
                "李四 360302********0022 女",
                "",
                "一（2）班",
                "姓名 身份证号 性别",
                "王五 360302********0033 男");

        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", "分班表.pdf");
        Document doc = new Document(raw, metadata);

        List<Document> result = transformer.apply(List.of(doc));
        String text = result.get(0).getText();

        assertTrue(text.contains("xx市xx学校分班表\n"), "标题前的文档前言应原样保留");
        assertTrue(text.contains("一（1）班\n"), "标题行本身不应被改写");
        assertTrue(text.contains("[一（1）班] 姓名 身份证号 性别"), "标题后第一行应带班级前缀");
        assertTrue(text.contains("[一（1）班] 张三 360302********0011 男"), "学生行应带所属班级前缀");
        assertTrue(text.contains("[一（1）班] 李四 360302********0022 女"), "同班第二行前缀应正确");
        assertTrue(text.contains("[一（2）班] 王五 360302********0033 男"), "切换班级后前缀应跟随切换");
        assertFalse(text.contains("[一（1）班] 王五"), "后一个班的学生不应带前一个班的前缀");
    }

    @Test
    void apply_plainDocumentWithoutHeaders_shouldReturnUnchanged() {
        // 负对照：普通技术文档没有班级标题，必须零副作用
        String raw = "Spring AI 是一个框架。\n它支持 RAG 检索增强生成。\n\n向量库支持 Milvus。";
        Document doc = new Document(raw);

        List<Document> result = transformer.apply(List.of(doc));

        assertEquals(1, result.size());
        assertEquals(raw, result.get(0).getText(), "普通文档内容必须原样返回");
    }

    @Test
    void apply_halfWidthParentheses_shouldAlsoMatch() {
        String raw = "一(3)班\n赵六 360302********0044 女";
        Document doc = new Document(raw);

        String text = transformer.apply(List.of(doc)).get(0).getText();

        assertTrue(text.contains("[一(3)班] 赵六"), "半角括号标题也应识别并改写");
    }

    @Test
    void apply_blankText_shouldReturnOriginal() {
        Document blank = new Document("   ");
        List<Document> result = transformer.apply(List.of(blank));

        assertEquals("   ", result.get(0).getText(), "空白文本应原样返回");
    }

    @Test
    void apply_metadataShouldBePreserved() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", "分班表.pdf");
        Document doc = new Document("一（1）班\n张三 360302********0011 男", metadata);

        Document result = transformer.apply(List.of(doc)).get(0);

        assertEquals("分班表.pdf", result.getMetadata().get("source"), "元数据必须完整保留");
    }

    @Test
    void apply_sectionHeaderIsolation_simulateChunkBoundary() {
        // 模拟切分边界：只检索到"学生行 + 下一班标题"的片段，学生行仍自描述归属
        String raw = String.join("\n",
                "一（6）班",
                "刘星月 360302********2545 女",
                "刘星晨 360302********2529 女",
                "一（7）班",
                "王子诣 360302********2518 男");
        Document doc = new Document(raw);

        String text = transformer.apply(List.of(doc)).get(0).getText();

        assertTrue(text.contains("[一（6）班] 刘星月"), "刘星月应带一（6）班前缀");
        assertTrue(text.contains("[一（7）班] 王子诣"), "下一位学生应带一（7）班前缀");
        assertFalse(text.contains("[一（7）班] 刘星月"), "刘星月绝不能被归属到一（7）班");
    }
}

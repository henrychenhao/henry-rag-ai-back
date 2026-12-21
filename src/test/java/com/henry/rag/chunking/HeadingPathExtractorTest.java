package com.henry.rag.chunking;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 标题 / 章节路径提取测试。
 */
class HeadingPathExtractorTest {

    @Test
    void markdownHeadings_buildNestedPath() {
        String text = "# 第一章 概述\n这是概述内容。\n## 1.1 背景\n这是背景内容。\n# 第二章 使用说明\n按步骤操作。";
        List<HeadingPathExtractor.Heading> headings = HeadingPathExtractor.scan(text);

        int overview = text.indexOf("这是概述");
        int background = text.indexOf("这是背景内容");
        int usage = text.indexOf("按步骤操作");

        assertEquals("第一章 概述", HeadingPathExtractor.pathAt(headings, overview));
        assertEquals("第一章 概述 > 1.1 背景", HeadingPathExtractor.pathAt(headings, background));
        assertEquals("第二章 使用说明", HeadingPathExtractor.pathAt(headings, usage));
    }

    @Test
    void chineseChapterAndSection_buildHierarchy() {
        String text = "第一章 总则\n为加强管理制定本制度。\n第一节 考勤管理\n迟到早退一次罚款5元。\n第二章 附则\n本制度自发布之日起执行。";
        List<HeadingPathExtractor.Heading> headings = HeadingPathExtractor.scan(text);

        assertEquals("第一章 总则", HeadingPathExtractor.pathAt(headings, text.indexOf("为加强")));
        assertEquals("第一章 总则 > 第一节 考勤管理", HeadingPathExtractor.pathAt(headings, text.indexOf("迟到")));
        assertEquals("第二章 附则", HeadingPathExtractor.pathAt(headings, text.indexOf("本制度自")));
    }

    @Test
    void numberedHeadings_inlineAfterSentenceAreRecognized() {
        String text = "评估聚焦核心能力。二、评测体系设计原则\n本方案采用双轨制评测。\n（一）数据集概况\n统一测试集约130万条。\n三、测试实施\n按计划推进。";
        List<HeadingPathExtractor.Heading> headings = HeadingPathExtractor.scan(text);

        assertEquals("二、评测体系设计原则", HeadingPathExtractor.pathAt(headings, text.indexOf("本方案")));
        assertEquals("二、评测体系设计原则 > （一）数据集概况",
                HeadingPathExtractor.pathAt(headings, text.indexOf("统一测试集")));
        assertEquals("三、测试实施", HeadingPathExtractor.pathAt(headings, text.indexOf("按计划")));
    }

    @Test
    void clauseLinesAreNotTreatedAsHeadings() {
        String text = "办公室规章制度\n1.职员不得迟到和早退。\n5.迟到、早退一次罚款5元。\n第12条 职员应保护客户资料。";
        List<HeadingPathExtractor.Heading> headings = HeadingPathExtractor.scan(text);
        assertTrue(headings.isEmpty(), "条款 / 数字编号不应被识别为章节标题: " + headings);
        assertEquals("", HeadingPathExtractor.pathAt(headings, 10));
    }

    @Test
    void offsetBeforeFirstHeading_returnsEmptyPath() {
        String text = "前言内容。\n# 第一章 概述\n正文。";
        List<HeadingPathExtractor.Heading> headings = HeadingPathExtractor.scan(text);
        assertEquals("", HeadingPathExtractor.pathAt(headings, 0));
    }

    @Test
    void documentTitle_prefersFileNameWithoutExtension() {
        assertEquals("企业办公室规章制度",
                HeadingPathExtractor.documentTitle("企业办公室规章制度.doc", "正文"));
        assertEquals("分班", HeadingPathExtractor.documentTitle("dir/分班.pdf", "正文"));
        assertEquals("说明文档", HeadingPathExtractor.documentTitle(null, "说明文档\n正文内容"));
        assertEquals("", HeadingPathExtractor.documentTitle("  ", "这是一句完整的话。"));
    }

    @Test
    void prefix_formatsTitleAndSection() {
        assertEquals("【文档：制度｜章节：第一章 总则 > 第一节 考勤】\n",
                HeadingPathExtractor.prefix("制度", "第一章 总则 > 第一节 考勤"));
        assertEquals("【文档：制度】\n", HeadingPathExtractor.prefix("制度", ""));
        assertEquals("【章节：第一章 总则】\n", HeadingPathExtractor.prefix("", "第一章 总则"));
        assertEquals("", HeadingPathExtractor.prefix("", ""));
        assertFalse(HeadingPathExtractor.prefix("制度", "").contains("｜"));
    }
}

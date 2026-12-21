package com.henry.rag.chunking;

import com.henry.rag.transformer.ClassSectionTransformer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ChunkingService 单元测试：覆盖各分片策略的边界、重叠、标题隔离、名单改写联动和参数校验。
 */
class ChunkingServiceTest {

    private final ChunkingService service = new ChunkingService(new ClassSectionTransformer());

    private static ChunkingOptions options(ChunkingStrategy strategy, Integer size, Integer overlap) {
        ChunkingOptions o = new ChunkingOptions();
        o.setStrategy(strategy.name());
        o.setChunkSize(size);
        o.setChunkOverlap(overlap);
        return o;
    }

    @Test
    void fixedSize_shouldRespectSizeAndOverlap() {
        String text = "0123456789".repeat(20); // 200 chars
        List<String> chunks = service.splitText(text, options(ChunkingStrategy.FIXED_SIZE, 100, 20));

        assertEquals(3, chunks.size());
        for (String chunk : chunks) {
            assertTrue(chunk.length() <= 100);
        }
        for (int i = 1; i < chunks.size(); i++) {
            String prevTail = chunks.get(i - 1).substring(chunks.get(i - 1).length() - 20);
            assertTrue(chunks.get(i).startsWith(prevTail), "下一片应以重叠内容开头");
        }
    }

    @Test
    void recursive_shouldRespectLimitAndCarryOverlap() {
        String sentence = "这是第X句测试文本，用来验证递归分片是否稳定。";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 30; i++) {
            sb.append(sentence.replace("X", String.valueOf(i)));
        }
        List<String> chunks = service.splitText(sb.toString(), options(ChunkingStrategy.RECURSIVE, 120, 30));

        assertTrue(chunks.size() > 1);
        for (int i = 0; i < chunks.size(); i++) {
            assertTrue(chunks.get(i).length() <= 120, "分片长度不应超过上限");
            if (i > 0) {
                String prevTail = chunks.get(i - 1).substring(chunks.get(i - 1).length() - 30);
                assertTrue(chunks.get(i).startsWith(prevTail), "相邻分片应携带 30 字重叠上下文");
            }
        }
    }

    @Test
    void paragraph_shouldKeepNaturalParagraphsWhole() {
        String p1 = "第一段内容。".repeat(20); // 120 chars
        String p2 = "第二段内容。".repeat(20);
        String p3 = "第三段内容。".repeat(20);
        String text = p1 + "\n\n" + p2 + "\n\n" + p3;

        List<String> chunks = service.splitText(text, options(ChunkingStrategy.PARAGRAPH, 200, 0));

        assertEquals(3, chunks.size());
        assertEquals(p1, chunks.get(0));
        assertEquals(p2, chunks.get(1));
        assertEquals(p3, chunks.get(2));
    }

    @Test
    void sentence_shouldSplitOnSentenceBoundary() {
        String text = "测试句子。".repeat(30); // 5 字 * 30 = 150 字
        List<String> chunks = service.splitText(text, options(ChunkingStrategy.SENTENCE, 100, 0));

        assertEquals(2, chunks.size());
        assertEquals(100, chunks.get(0).length());
        assertEquals(50, chunks.get(1).length());
        chunks.forEach(c -> assertTrue(c.endsWith("。"), "分片应在句子边界结束"));
    }

    @Test
    void heading_shouldKeepSectionsSeparate() {
        String text = "# 第一章 概述\n这是概述内容。\n\n## 1.1 背景\n这是背景内容。\n\n# 第二章 使用说明\n按步骤操作。";
        List<String> chunks = service.splitText(text, options(ChunkingStrategy.HEADING, 500, null));

        assertEquals(3, chunks.size());
        assertTrue(chunks.get(0).contains("第一章 概述"));
        assertFalse(chunks.get(0).contains("背景内容"));
        assertTrue(chunks.get(1).contains("1.1 背景"));
        assertFalse(chunks.get(1).contains("使用说明"));
        assertTrue(chunks.get(2).contains("第二章 使用说明"));
    }

    @Test
    void heading_shouldMergeTitleOnlySectionIntoNextSection() {
        String text = "# 文档标题\n## 小节标题\n这是正文内容。";
        List<String> chunks = service.splitText(text, options(ChunkingStrategy.HEADING, 500, null));

        assertEquals(1, chunks.size());
        assertTrue(chunks.get(0).contains("# 文档标题"));
        assertTrue(chunks.get(0).contains("这是正文内容。"));
    }

    @Test
    void rosterDocument_shouldKeepClassPrefixWithRecursiveStrategy() {
        String raw = String.join("\n",
                "xx市xx学校分班表",
                "一（1）班",
                "姓名 身份证号 性别",
                "张三 360302********0011 男",
                "李四 360302********0022 女",
                "一（2）班",
                "王五 360302********0033 男");
        List<Document> chunks = service.split(List.of(new Document(raw)), options(ChunkingStrategy.RECURSIVE, 100, 0));

        String all = chunks.stream().map(Document::getText).collect(java.util.stream.Collectors.joining("\n"));
        assertTrue(all.contains("[一（1）班] 张三"));
        assertTrue(all.contains("[一（1）班] 李四"));
        assertTrue(all.contains("[一（2）班] 王五"));
        assertFalse(all.contains("[一（1）班] 王五"));
    }

    @Test
    void defaultStrategy_shouldBeBackwardCompatibleTokenSplitter() {
        String text = "Spring AI 知识库分片测试。".repeat(120);
        List<String> chunks = service.splitText(text, new ChunkingOptions());

        assertFalse(chunks.isEmpty());
        chunks.forEach(c -> assertFalse(c.isBlank()));
        // 默认 Token 策略下未传参数时应使用历史默认策略
        assertEquals(ChunkingStrategy.DEFAULT_TOKEN, new ChunkingOptions().strategyEnum());
    }

    @Test
    void splitDocuments_shouldPreserveMetadataAndAddChunkInfo() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", "说明文档.md");
        Document doc = new Document("第一段内容。\n\n第二段内容。", metadata);

        List<Document> chunks = service.split(List.of(doc), options(ChunkingStrategy.RECURSIVE, 100, 0));

        assertFalse(chunks.isEmpty());
        for (int i = 0; i < chunks.size(); i++) {
            Map<String, Object> md = chunks.get(i).getMetadata();
            assertEquals("说明文档.md", md.get("source"));
            assertEquals(i, md.get("chunkIndex"));
            assertEquals("RECURSIVE", md.get("chunkStrategy"));
        }
    }

    @Test
    void split_shouldAddHeadingPrefixAndParentContext() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", "企业办公室规章制度.doc");
        String body = "1.职员不得迟到和早退，迟到、早退一次罚款5元。\n"
                + "2.职员工作时间不得做私活，发现一次罚款50元，劝解不听者作辞退处理。\n"
                + "3.职员上班期间不得玩游戏，发现一次罚款20元，劝解不听者给予记过处分。";
        Document doc = new Document("# 办公室规章制度\n" + body, metadata);

        List<Document> chunks = service.split(List.of(doc), options(ChunkingStrategy.SENTENCE, 100, 0));

        assertTrue(chunks.size() > 1, "应切成多个子分片");
        for (Document chunk : chunks) {
            Map<String, Object> md = chunk.getMetadata();
            String text = chunk.getText();
            assertTrue(text.startsWith("【文档：企业办公室规章制度｜章节：办公室规章制度】"), "分片文本应带标题 / 章节前缀: " + text);
            assertEquals("企业办公室规章制度", md.get("docTitle"));
            assertEquals("办公室规章制度", md.get("sectionPath"));
            assertNotNull(md.get("parentIndex"));
            assertNotNull(md.get("parentContent"));
            assertEquals(0, md.get("parentStartChunk"));
            String parent = String.valueOf(md.get("parentContent"));
            assertTrue(parent.contains("迟到"), "父分片应覆盖相邻子分片正文");
            assertTrue(parent.contains("玩游戏"));
            assertTrue(parent.startsWith("【文档：企业办公室规章制度｜章节：办公室规章制度】"));
        }
    }

    @Test
    void split_parentContextShouldNotCrossSections() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", "考勤制度.txt");
        String text = "# 第一章 考勤\n" + "迟到早退一次罚款5元。".repeat(15)
                + "\n# 第二章 行为规范\n" + "上班玩游戏一次罚款20元。".repeat(15);
        Document doc = new Document(text, metadata);

        List<Document> chunks = service.split(List.of(doc), options(ChunkingStrategy.HEADING, 100, 0));

        java.util.Set<Integer> sectionParents = new java.util.HashSet<>();
        for (Document chunk : chunks) {
            String path = String.valueOf(chunk.getMetadata().get("sectionPath"));
            String parent = String.valueOf(chunk.getMetadata().get("parentContent"));
            if (path.contains("考勤")) {
                assertFalse(parent.contains("玩游戏"), "第一章的父分片不应混入第二章内容");
            } else {
                assertFalse(parent.contains("迟到"), "第二章的父分片不应混入第一章内容");
            }
            sectionParents.add(chunk.getMetadata().get("parentIndex") == null ? -1
                    : ((Number) chunk.getMetadata().get("parentIndex")).intValue());
            assertTrue(chunk.getText().contains("章节：第一章 考勤") || chunk.getText().contains("章节：第二章 行为规范"));
        }
        assertTrue(sectionParents.size() >= 2, "不同章节应属于不同父分片");
    }

    @Test
    void invalidOptions_shouldThrowReadableMessage() {
        IllegalArgumentException overlapErr = assertThrows(IllegalArgumentException.class,
                () -> options(ChunkingStrategy.RECURSIVE, 100, 80).validate());
        assertTrue(overlapErr.getMessage().contains("50%"));

        IllegalArgumentException strategyErr = assertThrows(IllegalArgumentException.class, () -> {
            ChunkingOptions o = new ChunkingOptions();
            o.setStrategy("UNKNOWN");
            o.validate();
        });
        assertTrue(strategyErr.getMessage().contains("不支持的分片策略"));
    }
}

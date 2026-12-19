package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CitationStreamSanitizerTest {

    @Test
    void sanitizeDropsOutOfRangeAndKeepsValid() {
        String text = "罚款5元[5]，另有规定[1][3]。来源：(见[9])";
        assertEquals("罚款5元，另有规定[1][3]。来源：(见)", CitationStreamSanitizer.sanitize(text, 3));
    }

    @Test
    void sanitizeKeepsMarkdownLinks() {
        String text = "参见[文档](http://x)与[2]";
        assertEquals("参见[文档](http://x)与[2]", CitationStreamSanitizer.sanitize(text, 3));
    }

    @Test
    void sanitizeRemovesAllWhenNoReferences() {
        assertEquals("没有来源", CitationStreamSanitizer.sanitize("没有来源[1]", 0));
    }

    @Test
    void streamHandlesCitationSplitAcrossTokens() {
        CitationStreamSanitizer sanitizer = new CitationStreamSanitizer(3);
        String[] tokens = {"罚款5元", "[", "5", "]", "，详见", "[", "2", "]", "。"};
        StringBuilder out = new StringBuilder();
        for (String token : tokens) {
            out.append(sanitizer.accept(token));
        }
        out.append(sanitizer.flush());
        assertEquals("罚款5元，详见[2]。", out.toString());
    }

    @Test
    void streamHandlesWholeCitationInSingleTokenAndTrailingBracket() {
        CitationStreamSanitizer whole = new CitationStreamSanitizer(3);
        // 完整 [1] 在 token 末尾时先暂存，待下一 token 或流结束再输出，避免误伤 [1](url) 链接
        assertEquals("结论", whole.accept("结论[1]"));
        assertEquals("[1]", whole.flush());

        CitationStreamSanitizer sanitizer = new CitationStreamSanitizer(3);
        // 单独的 "[" 或 "[12" 暂存，后续补齐后再判定
        assertEquals("", sanitizer.accept("["));
        assertEquals("", sanitizer.accept("4"));
        assertEquals("", sanitizer.accept("]"));
        // 补齐后是越界的 [4]，剔除；后续文本正常输出
        assertEquals("，结束。", sanitizer.accept("，结束。"));
        assertEquals("", sanitizer.flush());
    }

    @Test
    void streamTreatsThreeDigitBracketAsLiteral() {
        CitationStreamSanitizer sanitizer = new CitationStreamSanitizer(3);
        String out = sanitizer.accept("编号[123]") + sanitizer.flush();
        assertEquals("编号[123]", out);
    }
}

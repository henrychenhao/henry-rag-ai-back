package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ToolCallingServiceTest {

    @Test
    void extractsNamedStringArgument() {
        assertEquals("李辰晞是男生还是女生？",
                ToolCallingService.extractArgument("{\"question\":\"李辰晞是男生还是女生？\"}", "question"));
        assertEquals("一（1）班有哪些女生",
                ToolCallingService.extractArgument("{\"query\":\"一（1）班有哪些女生\"}", "query"));
    }

    @Test
    void fallsBackToFirstStringWhenNamedArgumentMissing() {
        assertEquals("一（1）班有多少人",
                ToolCallingService.extractArgument("{\"q\":\"一（1）班有多少人\",\"topK\":5}", "question"));
    }

    @Test
    void fallsBackToNonStringValue() {
        assertEquals("53", ToolCallingService.extractArgument("{\"question\":53}", "question"));
    }

    @Test
    void toleratesPlainTextAndQuotedText() {
        assertEquals("查一下食堂在哪", ToolCallingService.extractArgument("查一下食堂在哪", "question"));
        assertEquals("查一下食堂在哪", ToolCallingService.extractArgument("\"查一下食堂在哪\"", "question"));
    }

    @Test
    void handlesNullAndBlank() {
        assertEquals("", ToolCallingService.extractArgument(null, "question"));
        assertEquals("", ToolCallingService.extractArgument("   ", "question"));
    }
}

package com.henry.rag.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QueryRewriterTest {

    @Test
    void skipsRewriteWhenNoHistoryOrQuestionIsStandalone() {
        assertFalse(QueryRewriter.needsRewrite("那上班玩游戏呢？", List.of()));
        // 独立完整的长问题不调用模型
        assertFalse(QueryRewriter.needsRewrite("迟到或者早退一次罚款多少钱？",
                List.of("用户：上班时间玩游戏罚款多少？", "助手：罚款20元[1]")));
        // 短追问依赖上文，需要改写
        assertTrue(QueryRewriter.needsRewrite("那上班玩游戏呢？",
                List.of("用户：迟到或者早退一次罚款多少钱？", "助手：罚款5元[1]")));
        // 含指代词的长追问也需要改写
        assertTrue(QueryRewriter.needsRewrite("那如果是周末加班的话公司会怎么处理呢？",
                List.of("用户：迟到罚款多少？", "助手：5元")));
    }

    @Test
    void cleansModelOutputPrefixesQuotesAndFences() {
        assertEquals("上班玩游戏罚款多少？", QueryRewriter.cleanRewrite("改写为：上班玩游戏罚款多少？"));
        assertEquals("上班玩游戏罚款多少？", QueryRewriter.cleanRewrite("  “上班玩游戏罚款多少？”  "));
        assertEquals("上班玩游戏罚款多少？", QueryRewriter.cleanRewrite("```\n上班玩游戏罚款多少？\n```"));
        assertEquals("钟斯宸在哪个班？", QueryRewriter.cleanRewrite("问句：\n钟斯宸在哪个班？\n说明：..."));
        assertNull(QueryRewriter.cleanRewrite(""));
        assertNull(QueryRewriter.cleanRewrite("无法改写，请提供更多信息"));
        assertNull(QueryRewriter.cleanRewrite("问".repeat(200)));
    }

    @Test
    void buildsPromptWithRecentConversationAndLatestQuestion() {
        String prompt = QueryRewriter.buildUserPrompt("那上班玩游戏呢？",
                List.of("用户：迟到罚款多少？", "助手：迟到一次罚款5元[1]"));

        assertTrue(prompt.contains("用户：迟到罚款多少？"));
        assertTrue(prompt.contains("助手：迟到一次罚款5元[1]"));
        assertTrue(prompt.contains("【最新问题】那上班玩游戏呢？"));
    }

    @Test
    void returnsOriginalWhenModelMissingOrDisabled() {
        QueryRewriter noModel = new QueryRewriter(null, null, true, 1000, 6);
        assertEquals("那上班玩游戏呢？", noModel.rewrite("那上班玩游戏呢？", "session-1"));

        QueryRewriter disabled = new QueryRewriter(null, null, false, 1000, 6);
        assertEquals("那上班玩游戏呢？", disabled.rewrite("那上班玩游戏呢？", "session-1"));

        QueryRewriter rewriter = new QueryRewriter(null, null, true, 1000, 6);
        assertEquals("", rewriter.rewrite("", "session-1"));
        assertNull(rewriter.rewrite(null, "session-1"));
    }
}

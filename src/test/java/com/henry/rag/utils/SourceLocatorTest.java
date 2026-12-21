package com.henry.rag.utils;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 原文件定位工具单测。
 */
class SourceLocatorTest {

    @Test
    void locateExactTextReturnsOriginalSpan() {
        String raw = "第一章 总则\n第一条 为规范公司管理，制定本制度。\n第二条 考勤规定如下。";
        String needle = "第一条 为规范公司管理，制定本制度。";
        SourceLocator.Span span = SourceLocator.locate(raw, needle);
        assertNotNull(span);
        assertEquals(needle, raw.substring(span.start(), span.end()));
    }

    @Test
    void locateToleratesWhitespaceAndFullWidthSpaceDifferences() {
        String raw = "员工   请假需  提前  申请，\u3000经部门负责人审批。";
        String needle = "员工 请假需 提前 申请， 经部门负责人审批。";
        SourceLocator.Span span = SourceLocator.locate(raw, needle);
        assertNotNull(span);
        String hit = raw.substring(span.start(), span.end());
        assertTrue(hit.startsWith("员工"));
        assertTrue(hit.endsWith("审批。"));
    }

    @Test
    void locateFallsBackToPrefixWhenChunkIsTruncated() {
        String raw = "制度正文开始。" + "考勤要求员工按时上下班，不得迟到早退。".repeat(30);
        // 模拟分片被截断：去掉末尾并补省略号，长度仍超过 400，需回退到前缀匹配
        String needle = raw.substring(7, raw.length() - 10) + "…";
        SourceLocator.Span span = SourceLocator.locate(raw, needle);
        assertNotNull(span);
        assertTrue(span.start() >= 7);
        assertTrue(span.end() - span.start() <= 560);
    }

    @Test
    void locateReturnsNullWhenNeedleMissing() {
        assertNull(SourceLocator.locate("公司考勤制度", "火星基地食堂菜单"));
        assertNull(SourceLocator.locate("", "任意"));
        assertNull(SourceLocator.locate("任意文本", ""));
    }

    @Test
    void locatePageFindsFirstMatchingPage() {
        List<String> pages = List.of(
                "封面\n一年级分班名单",
                "一（1）班\n李辰晞 女\n张小明 男",
                "一（2）班\n王小红 女"
        );
        assertEquals(2, SourceLocator.locatePage(pages, "李辰晞 女 张小明 男"));
        assertEquals(3, SourceLocator.locatePage(pages, "王小红"));
        assertEquals(-1, SourceLocator.locatePage(pages, "不存在的学生"));
    }

    @Test
    void locatePageIgnoresZeroWidthCharacters() {
        List<String> pages = List.of("第一页", "姓名：李\u200B辰晞");
        assertEquals(2, SourceLocator.locatePage(pages, "姓名：李辰晞"));
    }

    @Test
    void containsHandlesCrossPageJoinedText() {
        assertTrue(SourceLocator.contains("第一页结尾 分班名单开始", "分班名单"));
        assertFalse(SourceLocator.contains("第一页结尾", "分班名单"));
    }

    @Test
    void normalizeCollapsesWhitespace() {
        assertEquals("a b c", SourceLocator.normalize(" a  \n\t b\u3000\u00A0c "));
    }

    @Test
    void locateStripsRosterInlineMarkersBeforeMatching() {
        String raw = "一（1）班\n姓名 身份证号 性别\n李辰晞 360302 女\n文思涵 360313 女";
        // 花名册感知改写后的分片文本：每行带有 [一（1）班] 前缀，原文中并不存在
        String needle = "一（1）班\n[一（1）班] 姓名 身份证号 性别\n"
                + "[一（1）班] 李辰晞 360302 女\n[一（1）班] 文思涵 360313 女";
        SourceLocator.Span span = SourceLocator.locate(raw, needle);
        assertNotNull(span);
        assertTrue(raw.substring(span.start(), span.end()).contains("李辰晞"));
    }

    @Test
    void locatePageFallsBackToTokenVotingWhenLayoutDiffers() {
        List<String> pages = List.of(
                "封面",
                "一（1）班\n姓名 性别\n李辰晞 女\n文思涵 女\n王俊麒 男"
        );
        // 连续文本无法匹配（原文无「插入的说明行」），但关键词投票应定位到第 2 页
        String needle = "一（1）班\n姓名 性别\n插入的说明行\n李辰晞 女\n文思涵 女";
        assertEquals(2, SourceLocator.locatePage(pages, needle));
    }

    @Test
    void locatePageReturnsMinusOneWhenTokensDoNotHitEnoughPages() {
        List<String> pages = List.of("封面", "一（1）班\n姓名 性别");
        assertEquals(-1, SourceLocator.locatePage(pages, "火星基地 食堂菜单 今日供应"));
    }

    @Test
    void locateIgnoresSectionPrefixAndInlineMarkers() {
        String raw = "职员不得迟到和早退，迟到、早退一次罚款5元。";
        String needle = "【文档：企业办公室规章制度｜章节：第一章 考勤 > 第一节 迟到】\n职员不得迟到和早退，迟到、早退一次罚款5元。";
        SourceLocator.Span span = SourceLocator.locate(raw, needle);
        assertNotNull(span, "章节前缀不应影响原文定位");
        assertEquals(raw, raw.substring(span.start(), span.end()));
        assertEquals("张三 男", SourceLocator.stripInlineMarkers("【文档：分班表】\n[一（1）班] 张三 男"));
    }

    @Test
    void extractTokensDropsSingleCharsAndMaskedNumbers() {
        List<String> tokens = SourceLocator.extractTokens("[一（1）班] 李辰晞 360302********2522 女 男");
        assertTrue(tokens.contains("李辰晞"));
        assertFalse(tokens.contains("女"));
        assertFalse(tokens.contains("360302********2522"));
    }
}

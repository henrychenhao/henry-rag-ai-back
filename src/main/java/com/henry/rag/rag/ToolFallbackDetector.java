package com.henry.rag.rag;

import com.henry.rag.structured.StructuredColumn;
import com.henry.rag.structured.StructuredTableMeta;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Tool Calling 兜底路由检测器：规则关键词未直接命中时，判断问题是否「疑似需要精确查询结构化数据」。
 *
 * <p>与 {@link QueryRouter} 中的正则意图不同，这里不要求出现「多少 / 统计 / 名单」等固定词，
 * 而是通过两类信号做低置信度判断，命中后交由大模型通过 Tool Calling 自主选择查询工具：</p>
 *
 * <ol>
 *   <li><b>实体/字段信号</b>：问题中出现了已登记结构化表字段的示例值（如学生姓名「李辰晞」、
 *       班级「一（1）班」）或性别取值（男/女），说明问题很可能在查询某条结构化记录；</li>
 *   <li><b>口语化查询表述</b>：同时包含查询动作（查一下 / 帮我找 / 看看…）与数据对象/疑问词
 *       （谁 / 哪个班 / 成绩 / 学号…），而问题本身并不涉及制度、流程等文本问答。</li>
 * </ol>
 *
 * <p>涉及制度、流程、规定类的文本问题会被排除，继续走向量检索，避免把「一（1）班请假制度」
 * 这类文档问答误判为结构化查询。</p>
 */
public final class ToolFallbackDetector {

    private ToolFallbackDetector() {
    }

    /** 口语化查询动作 */
    private static final Pattern QUERY_ACTION = Pattern.compile(
            "(查一下|查一查|查下|查查|查询|帮我查|麻烦查|请查|找一下|找一找|找找|帮我找|看一下|帮我看看|看看|瞧瞧|"
                    + "确认一下|核实一下|告诉我|说说)");

    /** 数据对象 / 疑问词 */
    private static final Pattern DATA_TARGET = Pattern.compile(
            "(谁|哪位|哪一位|哪个班|哪一班|哪班|几班|学号|身份证|性别|男生|女生|男同学|女同学|成绩|分数|班主任|"
                    + "属于|是不是|是否在|在不在|在哪个|在哪里|在哪)");

    /** 制度、流程类文本问答特征：命中后仍走向量检索，不进入 Tool Calling 兜底 */
    private static final Pattern POLICY_INTENT = Pattern.compile(
            "(规定|制度|办法|流程|要求|规范|细则|条例|政策|准则|如何|怎么办|怎么|怎样|为什么|能否|可否|可不可以|"
                    + "允许|禁止|不得|罚|扣|请假|考勤|报销|审批|入职|离职|职责)");

    /** 性别类提问（结构化表中性别的示例值通常只有单个字「男 / 女」，需单独识别） */
    private static final Pattern GENDER_WORDS = Pattern.compile(
            "(男生|女生|男同学|女同学|男孩|女孩|男性|女性|性别)");

    private static final int MIN_SAMPLE_LEN = 2;

    private static final String ACTION_HINT = "数据查询表述";

    /**
     * 判断问题是否需要走 Tool Calling 兜底。
     *
     * @return 命中的信号描述（用于展示给使用人）；返回 {@code null} 表示不命中
     */
    public static String matchStructuredHint(String question, List<StructuredTableMeta> tables) {
        if (question == null || question.isBlank() || tables == null || tables.isEmpty()) {
            return null;
        }
        String q = question.strip();
        if (POLICY_INTENT.matcher(q).find()) {
            return null;
        }
        String nq = QueryRouter.normalizeForMatch(q);

        String bestHit = null;
        int bestLen = 0;
        for (StructuredTableMeta table : tables) {
            if (table == null || table.getColumns() == null) {
                continue;
            }
            for (StructuredColumn col : table.getColumns()) {
                if (col == null || isSystemColumn(col.getName())) {
                    continue;
                }
                // 1. 字段示例值命中（含全角/半角括号归一化）
                if (col.getSamples() != null) {
                    for (String sample : col.getSamples()) {
                        if (sample == null || sample.isBlank()) {
                            continue;
                        }
                        String ns = QueryRouter.normalizeForMatch(sample);
                        if (ns.length() < MIN_SAMPLE_LEN) {
                            // 单字示例值只认性别（男/女），避免「1」「2」这类序号误触发
                            continue;
                        }
                        if (nq.contains(ns) && ns.length() > bestLen) {
                            bestLen = ns.length();
                            bestHit = sample.strip();
                        }
                    }
                }
                // 2. 性别类提问
                if (isGenderColumn(col) && GENDER_WORDS.matcher(q).find()) {
                    String hint = col.getDescription() == null || col.getDescription().isBlank()
                            ? "性别" : col.getDescription();
                    if (bestHit == null || bestLen == 0) {
                        bestHit = hint;
                    }
                }
            }
        }
        if (bestHit != null) {
            return bestHit;
        }
        // 3. 口语化数据查询：查询动作 + 数据对象/疑问词同时出现
        if (QUERY_ACTION.matcher(q).find() && DATA_TARGET.matcher(q).find()) {
            return ACTION_HINT;
        }
        return null;
    }

    private static boolean isSystemColumn(String name) {
        if (name == null) {
            return true;
        }
        String lower = name.toLowerCase();
        return "id".equals(lower) || "seq".equals(lower) || "sort".equals(lower) || "row_num".equals(lower);
    }

    private static boolean isGenderColumn(StructuredColumn col) {
        String name = col.getName() == null ? "" : col.getName().toLowerCase();
        String desc = col.getDescription() == null ? "" : col.getDescription();
        if (name.contains("gender") || name.contains("sex") || desc.contains("性别")) {
            return true;
        }
        if (col.getSamples() != null) {
            for (String sample : col.getSamples()) {
                if ("男".equals(sample) || "女".equals(sample)) {
                    return true;
                }
            }
        }
        return false;
    }
}

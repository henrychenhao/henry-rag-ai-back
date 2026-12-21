package com.henry.rag.rag;

import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AccessScope;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.structured.StructuredTableMeta;
import com.henry.rag.utils.DocVersioning;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 查询路由器：一次请求进入后，先判断走哪条路。
 *
 * <ol>
 *   <li>动态知识库隔离：显式勾选文档 → 强制限定；未勾选 → 用问题与文件名的最长公共子串
 *       自动定位相关文档（≥3 个连续字符命中）；</li>
 *   <li>结构化查询意图 + 范围内存在已登记结构化表 → Text-to-SQL；</li>
 *   <li>总结 / 罗列 / 归纳类意图 → Map-Reduce 全量分批提炼；</li>
 *   <li>规则未命中但疑似需要精确查询结构化数据 → Tool Calling 兜底：由大模型自主选择工具；</li>
 *   <li>其余 → 向量检索（Top-K）；范围非空则带 Milvus 元数据过滤。</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QueryRouter {

    /** 结构化查询意图（强信号）：计数、求和、筛选、排序等可由 SQL 精确回答的问题 */
    static final Pattern STRUCTURED_INTENT = Pattern.compile(
            "(多少(个|名|人|位|条|项|次|班|间|岁|年|分|元)?|几名|几个|几人|几班|几次|几条|几项|"
                    + "总数|总计|合计|总共|一共|累计|人数|数量|总和|"
                    + "统计|汇总|平均|均值|最高|最低|最大|最小|最多|最少|排名|排序|前\\d+名?|第[一二三四五六七八九十\\d]+名|"
                    + "占比|比例|分布|每个.{0,4}班|各班|每班)");

    /**
     * 结构化查询意图（弱信号）：「名单」「有哪些人」这类词在制度类文本里同样常见
     * （如「把客户名单交给别的公司会怎么样」），单独命中时需排除文本问答特征才走 SQL，
     * 否则会把文档问答误判成结构化查询。
     */
    static final Pattern WEAK_STRUCTURED_INTENT = Pattern.compile(
            "(有哪些人|都有谁|都有哪些人|名单|列出.{0,8}(人|学生|名单))");

    /** 文本 / 制度 / 处置类问答特征：命中说明问的是文档里的规定或后果，结构化信号不再触发 SQL */
    static final Pattern TEXT_QA_INTENT = Pattern.compile(
            "(规定|制度|办法|流程|要求|规范|细则|条例|政策|准则|标准|"
                    + "怎么|怎样|如何|为什么|为啥|什么|是否|能否|可否|可不可以|吗|"
                    + "处理|处罚|处分|罚款|罚|扣|辞退|开除|奖励|违规|违纪|"
                    + "透露|泄露|泄密|保密|允许|禁止|不得)");

    /** 总结 / 全量归纳意图：需要覆盖全部内容而非 Top-K 单点事实 */
    static final Pattern SUMMARY_INTENT = Pattern.compile(
            "(总结|概括|归纳|摘要|梳理|大纲|目录|主要内容|主要讲|讲了什么|讲了啥|说了什么|讲了哪些|全文|通篇|"
                    + "整体|概述|列出所有|列出全部|全部内容|"
                    + "所有(的)?(规则|条款|规定|制度|要点|内容|步骤|流程|人员|学生|名单|班级|章节)|"
                    + "有哪些(规则|规定|条款|制度|要求|要点|内容|步骤|流程)|"
                    + "分别(是|有|讲|说明|写|介绍)|对比|比较|异同|要点|提炼|整理一下|汇总一下|给我一份|"
                    + "有多少条|有几条|多少条|多少项|有几项|多少个班|哪些班级)");

    private static final int AUTO_SCOPE_MIN_LCS = 3;

    private final AliOssFileMapper aliOssFileMapper;
    private final StructuredDataService structuredDataService;

    /**
     * 路由入口。
     *
     * @param question        用户问题
     * @param requestedSources 前端勾选的文档（文件名或 ID）
     */
    public RouteDecision route(String question, List<String> requestedSources) {
        return route(question, requestedSources, AccessScope.systemAdmin());
    }

    /**
     * 路由入口（带访问范围）：只允许在当前用户已授权的文档范围内选择 / 自动定位 / 检索。
     *
     * @param question         用户问题
     * @param requestedSources 前端勾选的文档（文件名或 ID）
     * @param accessScope      当前用户的有效访问范围（超出范围的勾选视为无权访问）
     */
    public RouteDecision route(String question, List<String> requestedSources, AccessScope accessScope) {
        String q = question == null ? "" : question.strip();
        AccessScope scope = accessScope == null ? AccessScope.systemAdmin() : accessScope;
        if (!scope.admin() && scope.docKeys().isEmpty()) {
            return RouteDecision.builder()
                    .mode(RagMode.SCOPED_VECTOR)
                    .scopeFiles(List.of())
                    .scopeDocKeys(Set.of())
                    .scopeSource("selected")
                    .scopeUnavailable(true)
                    .reason("当前账号暂无可访问的知识库资料，请联系管理员分配资料权限")
                    .build();
        }
        List<AliOssFile> files = aliOssFileMapper.selectList(null);
        if (files == null) {
            files = List.of();
        }
        if (!scope.admin()) {
            files = files.stream()
                    .filter(f -> scope.canAccess(AccessControlService.docKeyOf(f)))
                    .toList();
        }
        Map<String, String> idToName = new LinkedHashMap<>();
        List<String> allNames = new ArrayList<>();
        for (AliOssFile f : files) {
            if (f.getFileName() != null) {
                idToName.put(String.valueOf(f.getId()), f.getFileName());
                allNames.add(f.getFileName());
            }
        }

        // 1. 动态知识库隔离：显式范围
        List<String> scopeFiles = new ArrayList<>();
        String scopeSource = "all";
        if (requestedSources != null && !requestedSources.isEmpty()) {
            Set<String> validNames = new LinkedHashSet<>(allNames);
            for (String raw : requestedSources) {
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                String token = raw.strip();
                if (validNames.contains(token)) {
                    if (!scopeFiles.contains(token)) {
                        scopeFiles.add(token);
                    }
                } else if (idToName.containsKey(token)) {
                    String name = idToName.get(token);
                    if (!scopeFiles.contains(name)) {
                        scopeFiles.add(name);
                    }
                }
            }
            scopeSource = "selected";
            if (scopeFiles.isEmpty()) {
                return RouteDecision.builder()
                        .mode(RagMode.SCOPED_VECTOR)
                        .scopeFiles(List.of())
                        .scopeDocKeys(Set.of())
                        .scopeSource("selected")
                        .scopeUnavailable(true)
                        .reason("所选文档不存在或无权访问，请刷新文档列表后重试")
                        .build();
            }
        } else {
            // 2. 动态知识库隔离：按问题自动定位相关文档
            List<String> auto = detectAutoScope(q, allNames);
            if (!auto.isEmpty()) {
                scopeFiles = auto;
                scopeSource = "auto";
            }
        }

        String scopeNote = scopeNote(scopeSource, scopeFiles);
        Set<String> scopeDocKeys = resolveScopeDocKeys(scopeFiles, scope);

        // 3. 结构化查询（Text-to-SQL）
        List<StructuredTableMeta> scopeTables = filterTables(structuredDataService.listTables(scopeFiles), scopeDocKeys);
        if (isStructuredIntent(q) && !scopeTables.isEmpty()) {
            String tableNames = scopeTables.stream().map(StructuredTableMeta::getDisplayName).distinct()
                    .reduce((a, b) -> a + "、" + b).orElse("结构化表");
            String reason = "命中计数/统计/查询类意图，将在结构化表「" + tableNames + "」上执行只读 SQL 精确计算；"
                    + scopeNote;
            return RouteDecision.builder()
                    .mode(RagMode.STRUCTURED_SQL)
                    .scopeFiles(scopeFiles)
                    .scopeDocKeys(scopeDocKeys)
                    .scopeSource(scopeSource)
                    .structuredTables(scopeTables)
                    .reason(reason)
                    .build();
        }

        // 4. Map-Reduce 全文总结
        if (isSummaryIntent(q)) {
            String reason = "命中总结/全量归纳类意图，将覆盖" + (scopeFiles.isEmpty()
                    ? "全部知识库" : "「" + String.join("、", scopeFiles) + "」") + "的全部分片分批提炼后汇总；" + scopeNote;
            return RouteDecision.builder()
                    .mode(RagMode.MAP_REDUCE)
                    .scopeFiles(scopeFiles)
                    .scopeDocKeys(scopeDocKeys)
                    .scopeSource(scopeSource)
                    .reason(reason)
                    .build();
        }

        // 5. Tool Calling 兜底：正则未直接命中，但问题疑似需要精确查询结构化数据
        //    （如提到名单里的人名/班级等实体，或口语化的「查一下…是谁」），由大模型自主选择工具
        if (!scopeTables.isEmpty()) {
            String hint = ToolFallbackDetector.matchStructuredHint(q, scopeTables);
            if (hint != null) {
                String reason = "规则关键词未直接命中，但问题疑似需要精确查询结构化数据（命中：" + hint
                        + "），交由大模型通过 Tool Calling 自主选择查询工具兜底；" + scopeNote;
                return RouteDecision.builder()
                        .mode(RagMode.TOOL_CALLING)
                        .scopeFiles(scopeFiles)
                        .scopeDocKeys(scopeDocKeys)
                        .scopeSource(scopeSource)
                        .structuredTables(scopeTables)
                        .reason(reason)
                        .build();
            }
        }

        // 6. 常规向量检索
        RagMode mode = scopeFiles.isEmpty() ? RagMode.VECTOR : RagMode.SCOPED_VECTOR;
        String where = scopeFiles.isEmpty() ? "全部知识库" : "「" + String.join("、", scopeFiles) + "」";
        String reason = "常规事实问答，在" + where + "内按语义相似度检索 Top-K 分片；" + scopeNote;
        return RouteDecision.builder()
                .mode(mode)
                .scopeFiles(scopeFiles)
                .scopeDocKeys(scopeDocKeys)
                .scopeSource(scopeSource)
                .reason(reason)
                .build();
    }

    /**
     * 计算实际生效的 doc_key 范围：显式勾选 / 自动定位的文档优先；
     * 未限定范围时，管理员不限制（null），普通用户收敛为自己被授权的文档集合。
     */
    static Set<String> resolveScopeDocKeys(List<String> scopeFiles, AccessScope accessScope) {
        if (scopeFiles != null && !scopeFiles.isEmpty()) {
            Set<String> keys = new LinkedHashSet<>();
            for (String name : scopeFiles) {
                String key = DocVersioning.docKey(name);
                if (key == null) {
                    continue;
                }
                if (accessScope.admin() || accessScope.docKeys().contains(key)) {
                    keys.add(key);
                }
            }
            return keys;
        }
        return accessScope.admin() ? null : accessScope.docKeys();
    }

    /**
     * 结构化表同样按授权范围过滤：表归属文件对应的 doc_key 必须在生效范围内。
     */
    public static List<StructuredTableMeta> filterTables(List<StructuredTableMeta> tables, Set<String> scopeDocKeys) {
        if (tables == null || tables.isEmpty()) {
            return List.of();
        }
        if (scopeDocKeys == null) {
            return tables;
        }
        List<StructuredTableMeta> filtered = new ArrayList<>();
        for (StructuredTableMeta table : tables) {
            if (table == null) {
                continue;
            }
            String key = DocVersioning.docKey(table.getFileName());
            if (key != null && scopeDocKeys.contains(key)) {
                filtered.add(table);
            }
        }
        return filtered;
    }

    private static String scopeNote(String scopeSource, List<String> scopeFiles) {
        if (scopeFiles == null || scopeFiles.isEmpty()) {
            return "未限定范围";
        }
        return switch (scopeSource) {
            case "selected" -> "已限定所选文档";
            case "auto" -> "根据问题自动定位到相关文档（动态知识库隔离）";
            default -> "未限定范围";
        };
    }

    static boolean isStructuredIntent(String question) {
        if (question == null || question.isBlank()) {
            return false;
        }
        boolean matched = STRUCTURED_INTENT.matcher(question).find()
                || WEAK_STRUCTURED_INTENT.matcher(question).find();
        // 制度 / 处置类文本问答（如「迟到罚款多少钱」「把客户名单交出去会怎么样」）优先走文档检索，
        // 即使带了「多少 / 名单」也不进 SQL，避免拿统计问句去查结构化表再兜底
        return matched && !TEXT_QA_INTENT.matcher(question).find();
    }

    static boolean isSummaryIntent(String question) {
        return question != null && !question.isBlank()
                && SUMMARY_INTENT.matcher(question).find();
    }

    /**
     * 按问题与文件名的「最长公共子串」自动定位相关文档（≥3 个连续字符），
     * 仅保留命中最长的一组，避免范围过宽。
     */
    static List<String> detectAutoScope(String question, List<String> fileNames) {
        if (question == null || question.isBlank() || fileNames == null || fileNames.isEmpty()) {
            return List.of();
        }
        String q = normalizeForMatch(question);
        if (q.length() < AUTO_SCOPE_MIN_LCS) {
            return List.of();
        }
        Map<String, Integer> hitLengths = new LinkedHashMap<>();
        int maxLen = 0;
        for (String fileName : fileNames) {
            if (fileName == null || fileName.isBlank()) {
                continue;
            }
            String base = normalizeForMatch(stripExtension(fileName));
            if (base.length() < AUTO_SCOPE_MIN_LCS) {
                continue;
            }
            int lcs = longestCommonSubstring(q, base);
            if (lcs >= AUTO_SCOPE_MIN_LCS) {
                hitLengths.put(fileName, lcs);
                maxLen = Math.max(maxLen, lcs);
            }
        }
        if (hitLengths.isEmpty()) {
            return List.of();
        }
        int threshold = Math.max(AUTO_SCOPE_MIN_LCS, maxLen - 1);
        List<String> matched = new ArrayList<>();
        for (Map.Entry<String, Integer> entry : hitLengths.entrySet()) {
            if (entry.getValue() >= threshold) {
                matched.add(entry.getKey());
            }
        }
        // 多个文件命中相同时，保持文件列表顺序
        List<String> ordered = new ArrayList<>();
        for (String name : fileNames) {
            if (matched.contains(name) && !ordered.contains(name)) {
                ordered.add(name);
            }
        }
        return ordered;
    }

    static int longestCommonSubstring(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) {
            return 0;
        }
        int[] prev = new int[b.length() + 1];
        int max = 0;
        for (int i = 1; i <= a.length(); i++) {
            int[] cur = new int[b.length() + 1];
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= b.length(); j++) {
                if (ca == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                    if (cur[j] > max) {
                        max = cur[j];
                    }
                }
            }
            prev = cur;
        }
        return max;
    }

    static String normalizeForMatch(String text) {
        return text.replaceAll("[\\s\\p{Punct}，。？！、；：“”‘’（）【】《》]", "");
    }

    private static String stripExtension(String fileName) {
        int idx = fileName.lastIndexOf('.');
        return idx > 0 ? fileName.substring(0, idx) : fileName;
    }
}

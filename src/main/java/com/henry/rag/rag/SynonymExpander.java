package com.henry.rag.rag;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 领域同义词扩展器：仅作用于查询侧的关键词召回（BM25），不修改文档索引词项。
 *
 * <p>BM25 依赖词项精确匹配，「迟到 / 来晚」「辞退 / 开除」「罚款 / 扣钱」这类同义表达
 * 在字面上并不互通。查询时把命中的同义词一并送进倒排表检索，可以在不改变向量召回的前提下，
 * 补上口语化改写带来的字面漏召回。</p>
 *
 * <p>规则保持轻量：只维护少量高置信度的双向同义词组，不做通用近义词网，避免引入噪声。</p>
 */
public final class SynonymExpander {

    /** 高置信度双向同义词组：组内任意词命中，都会扩展出同组其他词参与关键词检索 */
    private static final List<List<String>> GROUPS = List.of(
            List.of("迟到", "晚到", "来晚", "迟到早退"),
            List.of("早退", "提前走", "提前下班"),
            List.of("罚款", "罚钱", "处罚", "扣钱", "交钱", "罚款处理"),
            List.of("辞退", "开除", "解雇", "劝退"),
            List.of("私活", "兼职", "接私活"),
            List.of("打架", "斗殴", "动手"),
            List.of("旷工", "缺勤", "无故缺勤"),
            List.of("请假", "批假", "休假", "请假条"),
            List.of("图纸", "方案图", "设计图", "图纸文件"),
            List.of("作废", "废纸", "废旧"),
            List.of("离岗", "串岗", "离开岗位", "擅自离岗"),
            List.of("主管", "部门主管", "领导", "负责人"),
            List.of("奖励", "经济奖励", "奖金"),
            List.of("玩游戏", "打游戏", "游戏", "摸鱼打游戏"),
            List.of("规定", "制度", "规章", "规则", "条款"),
            List.of("上班时间", "工作时间", "工作期间", "上班期间"),
            List.of("员工", "职员", "同事", "工作人员"),
            List.of("公司", "企业", "单位"),
            List.of("客户资料", "客户名单", "客户信息"),
            List.of("采购渠道", "进货渠道"),
            List.of("循环利用", "回收利用", "再利用"),
            List.of("整洁", "整齐", "干净")
    );

    private static final Map<String, Set<String>> SYNONYMS = build();

    private SynonymExpander() {
    }

    private static Map<String, Set<String>> build() {
        Map<String, Set<String>> map = new LinkedHashMap<>();
        for (List<String> group : GROUPS) {
            for (String word : group) {
                Set<String> others = map.computeIfAbsent(word, k -> new LinkedHashSet<>());
                for (String other : group) {
                    if (!other.equals(word)) {
                        others.add(other);
                    }
                }
            }
        }
        return map;
    }

    /**
     * 返回查询词的扩展词集合：只包含同义词，不包含查询词本身。
     */
    public static Set<String> expand(Collection<String> queryTerms) {
        Set<String> extra = new LinkedHashSet<>();
        if (queryTerms == null || queryTerms.isEmpty()) {
            return extra;
        }
        for (String term : queryTerms) {
            if (term == null || term.isBlank()) {
                continue;
            }
            Set<String> synonyms = SYNONYMS.get(term);
            if (synonyms != null) {
                for (String s : synonyms) {
                    if (!queryTerms.contains(s)) {
                        extra.add(s);
                    }
                }
            }
        }
        return extra;
    }

    /**
     * 某个查询词（或其同义词之一）是否存在于词表中，用于计算查询词覆盖率。
     */
    public static boolean anyMatches(Collection<String> postingTerms, String queryTerm) {
        if (queryTerm == null || queryTerm.isBlank() || postingTerms == null) {
            return false;
        }
        if (postingTerms.contains(queryTerm)) {
            return true;
        }
        Set<String> synonyms = SYNONYMS.get(queryTerm);
        if (synonyms == null) {
            return false;
        }
        for (String s : synonyms) {
            if (postingTerms.contains(s)) {
                return true;
            }
        }
        return false;
    }

    /** 诊断 / 测试用：某词的同义词数量 */
    static int synonymCount(String word) {
        Set<String> s = SYNONYMS.get(word);
        return s == null ? 0 : s.size();
    }
}

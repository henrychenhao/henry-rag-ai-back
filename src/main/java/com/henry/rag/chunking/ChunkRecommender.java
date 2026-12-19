package com.henry.rag.chunking;

import com.henry.rag.pojo.vo.ChunkRecommendationVO;
import com.henry.rag.pojo.vo.ChunkStrategyScoreVO;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;

/**
 * 分片策略智能推荐器。
 *
 * <p>使用人往往不知道该选哪种分片策略。这里不做"猜文档类型"，而是把同一份文档
 * 用全部候选策略各试切一遍，按可量化的切分质量指标打分，挑出最适合的一种：</p>
 *
 * <ul>
 *   <li><b>边界完整度</b>：分片是否落在句末标点 / 段落末 / 完整行尾，而不是把一句话拦腰截断；</li>
 *   <li><b>标题归属</b>：标题是否被孤立甩在分片末尾（与正文分离，RAG 召回时极易答非所问）；</li>
 *   <li><b>碎片率</b>：是否出现远短于目标长度的残片；</li>
 *   <li><b>长度均衡度</b>：各分片长度是否接近，避免长短悬殊导致向量语义漂移；</li>
 *   <li><b>结构匹配度</b>：文档是否有标题 / 段落 / 短句等结构特征，与策略的强项是否对路。</li>
 * </ul>
 *
 * <p>评分只是"哪种切法对这篇文档更稳妥"的相对比较，不依赖大模型，毫秒级完成，
 * 结果附带理由与各策略得分，方便使用人理解并自行改选。</p>
 */
@Service
public class ChunkRecommender {

    /** 参与对比的候选策略；列表顺序即同分时的优先顺序（通用稳妥的递归优先） */
    private static final List<ChunkingStrategy> CANDIDATES = List.of(
            ChunkingStrategy.RECURSIVE,
            ChunkingStrategy.PARAGRAPH,
            ChunkingStrategy.SENTENCE,
            ChunkingStrategy.HEADING,
            ChunkingStrategy.FIXED_SIZE,
            ChunkingStrategy.DEFAULT_TOKEN);

    /** 句末标点（中文全角与英文半角） */
    private static final String SENTENCE_END_CHARS = "。！？；!?;…";

    /** 句末可能跟的闭合符号，判断边界时先剥掉 */
    private static final String CLOSING_CHARS = "”’」』）)】》\"'";

    /** 短行阈值：名单条目、列表项、短标题这类行本身就是一个完整单元 */
    private static final int SHORT_LINE_LIMIT = 24;

    private final ChunkingService chunkingService;

    public ChunkRecommender(ChunkingService chunkingService) {
        this.chunkingService = chunkingService;
    }

    /**
     * 为文档推荐最优分片策略；文档无有效文本时返回 null。
     */
    public ChunkRecommendationVO recommend(List<Document> documents) {
        long begin = System.currentTimeMillis();
        if (documents == null || documents.isEmpty()) {
            return null;
        }
        String fullText = joinText(documents);
        if (fullText.isBlank()) {
            return null;
        }
        DocStats stats = analyze(fullText);

        List<ChunkStrategyScoreVO> candidates = new ArrayList<>();
        for (ChunkingStrategy strategy : CANDIDATES) {
            ChunkingOptions options = new ChunkingOptions();
            options.setStrategy(strategy.name());
            options.setChunkSize(strategy.getDefaultChunkSize());
            options.setChunkOverlap(strategy.getDefaultChunkOverlap());

            List<String> chunks = new ArrayList<>();
            for (Document document : documents) {
                String text = document.getText();
                if (text == null || text.isBlank()) {
                    continue;
                }
                chunks.addAll(chunkingService.splitText(text, options));
            }
            if (chunks.isEmpty()) {
                continue;
            }
            candidates.add(score(strategy, chunks, stats));
        }
        if (candidates.isEmpty()) {
            return null;
        }

        // 稳定排序：同分时保持 CANDIDATES 中的先后顺序
        candidates.sort((a, b) -> Integer.compare(b.getScore(), a.getScore()));
        ChunkStrategyScoreVO best = candidates.get(0);
        best.setRecommended(true);
        ChunkStrategyScoreVO runnerUp = candidates.size() > 1 ? candidates.get(1) : null;
        ChunkingStrategy bestStrategy = ChunkingStrategy.valueOf(best.getStrategy());

        long elapsed = System.currentTimeMillis() - begin;
        return ChunkRecommendationVO.builder()
                .strategy(bestStrategy.name())
                .strategyLabel(bestStrategy.getLabel())
                .strategyDescription(bestStrategy.getDescription())
                .chunkSize(bestStrategy.getDefaultChunkSize())
                .chunkOverlap(bestStrategy.getDefaultChunkOverlap())
                .sizeUnit(bestStrategy.getSizeUnit())
                .score(best.getScore())
                .reason(buildReason(bestStrategy, best, stats))
                .highlights(buildHighlights(best, runnerUp))
                .candidates(candidates)
                .elapsedMs(elapsed)
                .build();
    }

    // ---------------------------------------------------------------------
    // 评分模型
    // ---------------------------------------------------------------------

    private ChunkStrategyScoreVO score(ChunkingStrategy strategy, List<String> chunks, DocStats stats) {
        int count = chunks.size();
        int target = strategy.getDefaultChunkSize();
        int totalLen = 0;
        int minLen = Integer.MAX_VALUE;
        int maxLen = 0;
        int broken = 0;
        int orphan = 0;
        List<Integer> lens = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String chunk = chunks.get(i);
            int len = chunk.length();
            lens.add(len);
            totalLen += len;
            minLen = Math.min(minLen, len);
            maxLen = Math.max(maxLen, len);
            boolean last = i == count - 1;
            if (!last && !hasNaturalEnding(chunk)) {
                broken++;
            }
            if (!last && endsWithStandaloneHeading(chunk)) {
                orphan++;
            }
        }
        double avg = (double) totalLen / count;
        double sumSq = 0;
        for (int len : lens) {
            double d = len - avg;
            sumSq += d * d;
        }
        double cv = avg > 0 ? Math.sqrt(sumSq / count) / avg : 0;

        int fragment = 0;
        if (count > 1) {
            int fragLimit = Math.max(60, target / 4);
            for (int len : lens) {
                if (len < fragLimit) {
                    fragment++;
                }
            }
        }

        double brokenRate = (double) broken / count;
        double orphanRate = (double) orphan / count;
        double fragmentRate = (double) fragment / count;
        double fillRate = Math.min(1.0, avg / target);

        // 基线 85 分，再按质量指标扣分、按结构匹配加分，最终落在 0 ~ 100
        double score = 85.0;
        if (count > 1) {
            score -= 40.0 * brokenRate;          // 断句：最影响 RAG 语义完整
            score -= 30.0 * orphanRate;          // 标题孤立：标题和正文分离
            score -= 15.0 * fragmentRate;        // 过短碎片
            score -= 8.0 * Math.min(1.0, cv);    // 长度不均衡
            score -= 5.0 * (1.0 - fillRate);     // 分片普遍没吃满目标长度
        }
        score += structureAdjust(strategy, stats);
        int finalScore = (int) Math.max(0, Math.min(100, Math.round(score)));

        return ChunkStrategyScoreVO.builder()
                .strategy(strategy.name())
                .strategyLabel(strategy.getLabel())
                .score(finalScore)
                .recommended(false)
                .chunkCount(count)
                .avgChars((int) Math.round(avg))
                .brokenCount(broken)
                .brokenRate(round4(brokenRate))
                .orphanCount(orphan)
                .fragmentCount(fragment)
                .note(buildNote(count, brokenRate, orphan, fragment))
                .build();
    }

    /**
     * 结构先验：文档特征与该策略强项是否对路。
     */
    private static double structureAdjust(ChunkingStrategy strategy, DocStats stats) {
        return switch (strategy) {
            case HEADING -> stats.headingCount >= 2 ? 10.0 : -12.0;
            case PARAGRAPH -> stats.paragraphCount >= 3 ? 4.0 : 0.0;
            case SENTENCE -> stats.sentenceCount >= 8 ? 3.0 : 0.0;
            case RECURSIVE -> 2.0;
            case FIXED_SIZE -> -4.0;
            case DEFAULT_TOKEN -> -6.0;
        };
    }

    // ---------------------------------------------------------------------
    // 边界 / 标题判定
    // ---------------------------------------------------------------------

    /**
     * 分片结尾是否落在自然边界：句末标点、完整行尾或很短的条目行。
     */
    private static boolean hasNaturalEnding(String chunk) {
        String s = chunk.stripTrailing();
        if (s.isEmpty()) {
            return true;
        }
        int nl = s.lastIndexOf('\n');
        String lastLine = (nl >= 0 ? s.substring(nl + 1) : s).strip();
        if (lastLine.isEmpty() || lastLine.length() <= SHORT_LINE_LIMIT) {
            // 短行（名单条目、列表项、短标题等）本身就是一个自然单元
            return true;
        }
        int i = lastLine.length() - 1;
        while (i >= 0 && CLOSING_CHARS.indexOf(lastLine.charAt(i)) >= 0) {
            i--;
        }
        if (i < 0) {
            return false;
        }
        char c = lastLine.charAt(i);
        return SENTENCE_END_CHARS.indexOf(c) >= 0 || c == '.';
    }

    /**
     * 分片最后一行是否是一个孤立的标题（标题落在片尾，正文被分到下一片）。
     */
    private static boolean endsWithStandaloneHeading(String chunk) {
        String s = chunk.stripTrailing();
        if (s.isEmpty()) {
            return false;
        }
        int nl = s.lastIndexOf('\n');
        String lastLine = nl >= 0 ? s.substring(nl + 1) : s;
        return ChunkingService.isHeadingLine(lastLine);
    }

    // ---------------------------------------------------------------------
    // 文档结构统计
    // ---------------------------------------------------------------------

    private static DocStats analyze(String text) {
        DocStats stats = new DocStats();
        stats.totalChars = text.strip().length();

        int headings = 0;
        for (String line : text.split("\n")) {
            if (ChunkingService.isHeadingLine(line)) {
                headings++;
            }
        }
        stats.headingCount = headings;

        int paragraphs = 0;
        for (String p : text.split("\\n\\s*\\n")) {
            if (!p.isBlank()) {
                paragraphs++;
            }
        }
        stats.paragraphCount = paragraphs;

        int sentences = 0;
        Matcher matcher = ChunkingService.SENTENCE_BOUNDARY.matcher(text);
        while (matcher.find()) {
            sentences++;
        }
        stats.sentenceCount = sentences;
        return stats;
    }

    private static String joinText(List<Document> documents) {
        StringBuilder sb = new StringBuilder();
        for (Document document : documents) {
            String text = document.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("\n\n");
            }
            sb.append(text);
        }
        return sb.toString();
    }

    // ---------------------------------------------------------------------
    // 文案生成
    // ---------------------------------------------------------------------

    private static String buildNote(int count, double brokenRate, int orphan, int fragment) {
        if (count == 1) {
            return "整篇 1 片，不切分";
        }
        List<String> parts = new ArrayList<>();
        if (brokenRate > 0.0001) {
            parts.add("断句率 " + pct(brokenRate));
        }
        if (orphan > 0) {
            parts.add("孤立标题 " + orphan + " 个");
        }
        if (fragment > 0) {
            parts.add("过短碎片 " + fragment + " 个");
        }
        if (parts.isEmpty()) {
            return "边界完整，无明显问题";
        }
        return String.join("，", parts);
    }

    private static String buildReason(ChunkingStrategy best, ChunkStrategyScoreVO bestScore, DocStats stats) {
        int count = bestScore.getChunkCount();
        if (count <= 1) {
            return "文档共 " + stats.totalChars + " 字，单个分片即可完整保留全文，无需进一步切分。";
        }
        StringBuilder sb = new StringBuilder();
        switch (best) {
            case HEADING -> sb.append("识别到 ").append(stats.headingCount)
                    .append(" 个标题/章节，按标题结构切分可让每个分片保留完整章节");
            case PARAGRAPH -> sb.append("识别到 ").append(stats.paragraphCount)
                    .append(" 个自然段落，按段落合并切分可避免同一段落被拆散");
            case SENTENCE -> sb.append("文档以短句/条款为主，在句末标点处切分能保证不断句、语义完整");
            case RECURSIVE -> sb.append("文档结构较通用，按「段落→句子→标点」逐级回退切分，尽量落在自然边界并带上下文重叠");
            case FIXED_SIZE -> sb.append("文档缺少自然段落和句子边界（日志/代码类文本），按固定长度切分更均匀可控");
            case DEFAULT_TOKEN -> sb.append("默认 Token 策略与原有行为保持一致");
        }
        sb.append("；本次共切出 ").append(count).append(" 片，平均 ").append(bestScore.getAvgChars()).append(" 字/片");
        if (bestScore.getBrokenCount() == 0) {
            sb.append("，断句 0 处");
        } else {
            sb.append("，断句率 ").append(pct(bestScore.getBrokenRate()));
        }
        if (bestScore.getOrphanCount() == 0) {
            sb.append("，无标题孤立");
        }
        if (bestScore.getFragmentCount() > 0) {
            sb.append("，过短碎片 ").append(bestScore.getFragmentCount()).append(" 个");
        }
        sb.append("。");
        return sb.toString();
    }

    private static List<String> buildHighlights(ChunkStrategyScoreVO best, ChunkStrategyScoreVO runnerUp) {
        List<String> highlights = new ArrayList<>();
        highlights.add(best.getBrokenCount() == 0
                ? "分片边界全部落在句末 / 段落 / 行边界，0 处断句"
                : "断句率 " + pct(best.getBrokenRate()) + "，在候选策略中较低");
        highlights.add(best.getOrphanCount() == 0
                ? "没有标题被单独甩在片尾，标题与正文不分离"
                : "存在 " + best.getOrphanCount() + " 个孤立标题（标题落在片尾）");
        if (best.getChunkCount() > 1) {
            StringBuilder sb = new StringBuilder();
            sb.append("共 ").append(best.getChunkCount()).append(" 片，平均 ")
                    .append(best.getAvgChars()).append(" 字/片");
            if (runnerUp != null && best.getScore() > runnerUp.getScore()) {
                sb.append("，匹配度高于次优「").append(runnerUp.getStrategyLabel())
                        .append("」（").append(runnerUp.getScore()).append(" 分）");
            }
            highlights.add(sb.toString());
        }
        return highlights;
    }

    private static String pct(double rate) {
        return String.format("%.1f%%", rate * 100);
    }

    private static double round4(double value) {
        return Math.round(value * 10000d) / 10000d;
    }

    private static final class DocStats {
        int totalChars;
        int headingCount;
        int paragraphCount;
        int sentenceCount;
    }
}

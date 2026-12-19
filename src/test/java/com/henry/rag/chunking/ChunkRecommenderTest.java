package com.henry.rag.chunking;

import com.henry.rag.pojo.vo.ChunkRecommendationVO;
import com.henry.rag.pojo.vo.ChunkStrategyScoreVO;
import com.henry.rag.transformer.ClassSectionTransformer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ChunkRecommender 单元测试：验证不同结构文档的推荐方向、评分排序与兜底行为。
 */
class ChunkRecommenderTest {

    private final ChunkingService service = new ChunkingService(new ClassSectionTransformer());
    private final ChunkRecommender recommender = new ChunkRecommender(service);

    private static List<Document> doc(String text) {
        return List.of(new Document(text));
    }

    @Test
    void headingDocument_shouldRecommendHeading() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 3; i++) {
            sb.append("## 第").append(i).append("章 标题").append(i).append("\n\n");
            for (int j = 1; j <= 6; j++) {
                sb.append("这是第").append(i).append("章的第").append(j)
                        .append("句说明文字，用于验证标题结构分片的推荐逻辑是否正确。");
            }
            sb.append("\n\n");
        }
        ChunkRecommendationVO rec = recommender.recommend(doc(sb.toString()));

        assertNotNull(rec);
        assertEquals("HEADING", rec.getStrategy());
        assertEquals(ChunkingStrategy.HEADING.getDefaultChunkSize(), rec.getChunkSize());
        assertTrue(rec.getScore() >= 80, "推荐得分应在 80 以上，实际 " + rec.getScore());
        assertTrue(rec.getReason().contains("标题"));
        assertNotNull(rec.getHighlights());
        assertFalse(rec.getHighlights().isEmpty());

        List<ChunkStrategyScoreVO> candidates = rec.getCandidates();
        assertEquals(6, candidates.size(), "应评估全部 6 种候选策略");
        long recommendedCount = candidates.stream().filter(ChunkStrategyScoreVO::getRecommended).count();
        assertEquals(1, recommendedCount, "只能有一个推荐策略");
        assertEquals("HEADING", candidates.get(0).getStrategy(), "候选列表应按得分降序，首位即推荐策略");
        for (int i = 1; i < candidates.size(); i++) {
            assertTrue(candidates.get(i - 1).getScore() >= candidates.get(i).getScore());
        }
    }

    @Test
    void plainArticle_shouldRecommendNaturalBoundaryStrategy() {
        String para = "知识库的检索效果很大程度上取决于文档切分的质量，切分过粗容易混入无关信息，切分过细又会丢失上下文，"
                + "因此需要让每个分片尽量落在句末标点与段落边界上，同时保持适当的长度与重叠。";
        StringBuilder sb = new StringBuilder();
        for (int p = 0; p < 5; p++) {
            for (int i = 0; i < 25; i++) {
                sb.append(para);
            }
            sb.append("\n\n");
        }
        ChunkRecommendationVO rec = recommender.recommend(doc(sb.toString()));

        assertNotNull(rec);
        assertTrue(List.of("RECURSIVE", "PARAGRAPH", "SENTENCE").contains(rec.getStrategy()),
                "普通长文应推荐按自然边界切分的策略，实际 " + rec.getStrategy());
        ChunkStrategyScoreVO best = rec.getCandidates().get(0);
        assertTrue(best.getChunkCount() > 1);
        assertEquals(0, best.getBrokenCount(), "推荐策略不应把句子拦腰截断");
    }

    @Test
    void shortText_shouldKeepSingleChunk() {
        ChunkRecommendationVO rec = recommender.recommend(doc("## 说明\n这是一段很短的说明文字。"));

        assertNotNull(rec);
        assertTrue(rec.getReason().contains("单个分片"), "短文本应提示无需进一步切分，实际理由：" + rec.getReason());
        assertEquals(1, rec.getCandidates().get(0).getChunkCount());
    }

    @Test
    void lineListWithoutPunctuation_shouldNotBreakLines() {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= 60; i++) {
            sb.append("学生").append(i).append(" 男 2008年").append(i % 12 + 1)
                    .append("月出生 一年级").append(i % 5 + 1).append("班\n");
        }
        ChunkRecommendationVO rec = recommender.recommend(doc(sb.toString()));

        assertNotNull(rec);
        ChunkStrategyScoreVO best = rec.getCandidates().get(0);
        assertTrue(best.getChunkCount() >= 2, "应切出多个分片");
        assertEquals(0, best.getBrokenCount(), "逐行条目应保持整行完整，不应判定为断句");
        assertEquals(0, best.getOrphanCount());
    }

    @Test
    void emptyOrBlank_shouldReturnNull() {
        assertNull(recommender.recommend(null));
        assertNull(recommender.recommend(List.of()));
        assertNull(recommender.recommend(doc("   \n  ")));
    }

    @Test
    void autoOptionsFlag_shouldRecognizeAutoCaseInsensitively() {
        ChunkingOptions opt = new ChunkingOptions();
        opt.setStrategy("auto");
        assertTrue(opt.isAuto());
        opt.setStrategy("RECURSIVE");
        assertFalse(opt.isAuto());
    }
}

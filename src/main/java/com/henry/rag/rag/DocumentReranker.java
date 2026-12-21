package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 向量召回后的精排器（DashScope gte-rerank-v2）。
 *
 * <p>向量检索按语义相似度召回，容易把「字面相似但主题无关」的分片排在前面；
 * 精排模型对「问题 - 分片」逐对打分后重排，并丢弃低于阈值的片段，减少无关内容进入上下文。</p>
 *
 * <p>直接调用 DashScope HTTP 接口并设置短超时，避免框架级重试把非核心的精排失败放大成分钟级延迟；
 * 未启用、超时、报错或返回空结果时原样返回输入列表，绝不影响主链路。</p>
 */
@Slf4j
@Component
public class DocumentReranker {

    /** 单次送入精排的候选上限，避免扩大召回后一次请求携带过多分片导致超时 */
    static final int MAX_CANDIDATES = 30;
    /** 回写精排分数的 metadata 键，供过滤阶段按精排相关性裁剪 */
    public static final String METADATA_RERANK_SCORE = "rerankScore";

    private static final String RERANK_PATH = "/api/v1/services/rerank/text-rerank/text-rerank";
    /** 单个文档送去精排时的最大字符数，避免超长分片拖慢接口或触发长度限制 */
    private static final int MAX_DOC_TEXT_CHARS = 3000;
    /** 问题最大字符数 */
    private static final int MAX_QUERY_CHARS = 1000;

    private final RestClient restClient;
    private final boolean enabled;
    private final String model;
    private final int topN;
    private final double minScore;
    private final String apiKey;

    @Autowired
    public DocumentReranker(RestClient.Builder builder,
                            @Value("${kb.rag.rerank.enabled:true}") boolean enabled,
                            @Value("${kb.rag.rerank.model:gte-rerank-v2}") String model,
                            @Value("${kb.rag.rerank.top-n:6}") int topN,
                            @Value("${kb.rag.rerank.min-score:0.05}") double minScore,
                            @Value("${kb.rag.rerank.timeout-ms:4000}") int timeoutMs,
                            @Value("${kb.rag.rerank.base-url:https://dashscope.aliyuncs.com}") String baseUrl,
                            @Value("${spring.ai.dashscope.api-key:}") String apiKey) {
        this(buildClient(builder, baseUrl, timeoutMs), enabled, model, topN, minScore, apiKey);
    }

    DocumentReranker(RestClient restClient, boolean enabled, String model, int topN,
                     double minScore, String apiKey) {
        this.restClient = restClient;
        this.enabled = enabled;
        this.model = model == null || model.isBlank() ? "gte-rerank-v2" : model;
        this.topN = topN > 0 ? topN : 6;
        this.minScore = Math.max(0.0, minScore);
        this.apiKey = apiKey == null ? "" : apiKey.strip();
    }

    private static RestClient buildClient(RestClient.Builder builder, String baseUrl, int timeoutMs) {
        int timeout = Math.max(500, timeoutMs);
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(timeout, 2000));
        factory.setReadTimeout(timeout);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    /**
     * 对候选分片按问题相关性精排。
     *
     * <p>返回的分片会带上 {@value #METADATA_RERANK_SCORE} 元数据，下游可据此做相关性裁剪；
     * 未启用、失败或超时时原样返回输入列表（不带精排分数），由调用方回退到向量分过滤。</p>
     *
     * @param query 用户问题
     * @param docs  待精排的候选分片（允许包含向量与关键词两路召回结果）
     * @return 精排后的分片列表（顺序即精排相关性，可能为空表示全部低于阈值），失败时返回原列表
     */
    public List<Document> rerank(String query, List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return List.of();
        }
        if (!enabled || apiKey.isBlank() || query == null || query.isBlank()) {
            return docs;
        }
        List<Document> candidates = docs;
        if (candidates.size() > MAX_CANDIDATES) {
            log.debug("精排候选 {} 条，仅取前 {} 条送入精排", candidates.size(), MAX_CANDIDATES);
            candidates = candidates.subList(0, MAX_CANDIDATES);
        }
        int limit = Math.max(1, Math.min(topN, candidates.size()));
        try {
            Map<String, Object> parameters = new LinkedHashMap<>();
            parameters.put("return_documents", false);
            parameters.put("top_n", limit);
            Map<String, Object> input = new LinkedHashMap<>();
            input.put("query", truncate(query, MAX_QUERY_CHARS));
            List<String> inputs = new ArrayList<>(candidates.size());
            for (Document doc : candidates) {
                inputs.add(truncate(doc.getText(), MAX_DOC_TEXT_CHARS));
            }
            input.put("documents", inputs);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("input", input);
            body.put("parameters", parameters);

            String raw = restClient.post()
                    .uri(RERANK_PATH)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);
            if (raw == null || raw.isBlank()) {
                log.warn("Rerank 返回空响应，降级为原候选排序（候选 {} 条）", candidates.size());
                return candidates;
            }
            JSONObject resp = JSON.parseObject(raw);
            JSONObject output = resp == null ? null : resp.getJSONObject("output");
            JSONArray results = output == null ? null : output.getJSONArray("results");
            if (results == null || results.isEmpty()) {
                log.warn("Rerank 返回空结果，降级为原候选排序（候选 {} 条）", candidates.size());
                return candidates;
            }
            List<Hit> hits = new ArrayList<>(results.size());
            for (int i = 0; i < results.size(); i++) {
                JSONObject item = results.getJSONObject(i);
                if (item == null) {
                    continue;
                }
                Integer index = item.getInteger("index");
                Double score = item.getDouble("relevance_score");
                if (index == null || score == null || index < 0 || index >= candidates.size()) {
                    continue;
                }
                hits.add(new Hit(index, score));
            }
            // 不依赖接口返回顺序，按相关性分数降序重新排序
            hits.sort(Comparator.comparingDouble(Hit::score).reversed());
            List<Document> reranked = new ArrayList<>(limit);
            for (Hit hit : hits) {
                if (reranked.size() >= limit) {
                    break;
                }
                if (hit.score() < minScore) {
                    continue;
                }
                reranked.add(withRerankScore(candidates.get(hit.index()), hit.score()));
            }
            log.debug("Rerank 完成：候选 {} 条，保留 {} 条（topN={}，minScore={}，scores={}）",
                    candidates.size(), reranked.size(), limit, minScore,
                    hits.stream().map(h -> String.format("%.3f", h.score())).toList());
            return reranked;
        } catch (Exception e) {
            log.warn("Rerank 调用失败，降级为原候选排序: {}", e.getMessage());
            return candidates;
        }
    }

    /**
     * 复制分片并写入精排分数元数据（不覆盖原有的向量分数与其它元数据）。
     */
    private static Document withRerankScore(Document doc, double score) {
        Map<String, Object> metadata = doc.getMetadata() == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(doc.getMetadata());
        metadata.put(METADATA_RERANK_SCORE, score);
        return Document.builder()
                .id(doc.getId())
                .text(doc.getText())
                .metadata(metadata)
                .score(doc.getScore())
                .build();
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    private record Hit(int index, double score) {
    }
}

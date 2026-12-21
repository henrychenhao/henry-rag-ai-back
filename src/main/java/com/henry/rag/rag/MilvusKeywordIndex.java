package com.henry.rag.rag;

import com.google.gson.JsonObject;
import io.milvus.common.clientenum.FunctionType;
import io.milvus.v2.client.ConnectConfig;
import io.milvus.v2.client.MilvusClientV2;
import io.milvus.v2.common.DataType;
import io.milvus.v2.common.IndexParam;
import io.milvus.v2.service.collection.request.CreateCollectionReq;
import io.milvus.v2.service.collection.request.DescribeCollectionReq;
import io.milvus.v2.service.collection.request.DropCollectionReq;
import io.milvus.v2.service.collection.request.HasCollectionReq;
import io.milvus.v2.service.collection.response.DescribeCollectionResp;
import io.milvus.v2.service.collection.request.LoadCollectionReq;
import io.milvus.v2.service.index.request.CreateIndexReq;
import io.milvus.v2.service.vector.request.DeleteReq;
import io.milvus.v2.service.vector.request.InsertReq;
import io.milvus.v2.service.vector.request.QueryReq;
import io.milvus.v2.service.vector.request.SearchReq;
import io.milvus.v2.service.vector.request.data.EmbeddedText;
import io.milvus.v2.service.vector.response.QueryResp;
import io.milvus.v2.service.vector.response.SearchResp;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Milvus 全文检索集合（独立于向量集合）：关键词召回不再把全量分片拉进内存建 BM25 索引，
 * 而是把分片文本写入专用集合 {@code chunk_keyword}，由 Milvus 2.5 的
 * 「中文分析器 + BM25 函数 + 稀疏向量倒排索引」在服务端完成分词、打分与 Top-K 检索。
 *
 * <p>集合结构：</p>
 * <ul>
 *   <li>{@code chunk_id}：分片主键（与向量集合 {@code vector_store.doc_id} 一致）；</li>
 *   <li>{@code source}：来源文件名；</li>
 *   <li>{@code doc_key}：逻辑文档标识，用于按文档权限与范围过滤（doc_key in [...]）；</li>
 *   <li>{@code chunk_index}：分片序号；</li>
 *   <li>{@code text}：分片正文（开启分析器，BM25 函数的输入字段）；</li>
 *   <li>{@code sparse}：BM25 函数输出的稀疏向量，建 {@code SPARSE_INVERTED_INDEX} 索引。</li>
 * </ul>
 *
 * <p>写入与删除由入库/替换/彻底删除链路写穿调用；启动时由 {@link KeywordRetriever} 做一次
 * 全量差异同步，保证历史分片与集合内容一致。</p>
 */
@Slf4j
@Component
public class MilvusKeywordIndex {

    /** 单条写入的分片正文最大字符数（UTF-8 中文 3 字节，控制在 VarChar 65535 字节上限内） */
    static final int MAX_TEXT_CHARS = 20000;
    /** 来源文件名最大字符数 */
    static final int MAX_SOURCE_CHARS = 300;
    /** 逻辑文档标识最大字符数 */
    static final int MAX_DOC_KEY_CHARS = 500;
    /** 单批写入条数 */
    static final int INSERT_BATCH = 200;
    /** 单批删除条数（过滤表达式中 id 列表长度） */
    static final int DELETE_BATCH = 200;

    /** 全文检索命中：分片 id 与 BM25 分数 */
    public record Hit(String id, double score) {
    }

    /** 写入全文索引的分片记录 */
    public record Chunk(String id, String source, String docKey, int chunkIndex, String text) {
    }

    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String collection;
    private final String analyzer;

    private final Object lock = new Object();
    private volatile MilvusClientV2 client;
    private volatile boolean ready;

    public MilvusKeywordIndex(@Value("${spring.ai.vectorstore.milvus.client.host:localhost}") String host,
                              @Value("${spring.ai.vectorstore.milvus.client.port:19530}") int port,
                              @Value("${spring.ai.vectorstore.milvus.client.username:}") String username,
                              @Value("${spring.ai.vectorstore.milvus.client.password:}") String password,
                              @Value("${kb.rag.hybrid.keyword-collection:chunk_keyword}") String collection,
                              @Value("${kb.rag.hybrid.analyzer:chinese}") String analyzer) {
        this.host = host == null || host.isBlank() ? "localhost" : host.strip();
        this.port = port;
        this.username = username == null ? "" : username.strip();
        this.password = password == null ? "" : password.strip();
        this.collection = collection == null || collection.isBlank() ? "chunk_keyword" : collection.strip();
        this.analyzer = analyzer == null || analyzer.isBlank() ? "chinese" : analyzer.strip();
    }

    /**
     * 确保集合存在、索引已建并已加载；集合缺失时自动创建（BM25 函数 + 稀疏倒排索引）。
     */
    public void ensureReady() {
        if (ready) {
            return;
        }
        synchronized (lock) {
            if (ready) {
                return;
            }
            MilvusClientV2 c = client();
            boolean exists = Boolean.TRUE.equals(c.hasCollection(
                    HasCollectionReq.builder().collectionName(collection).build()));
            if (exists && !hasDocKeyField(c)) {
                // 旧版全文集合缺少 doc_key 列（无法按授权范围过滤）：直接重建，由启动差异同步补齐数据
                c.dropCollection(DropCollectionReq.builder().collectionName(collection).build());
                exists = false;
                log.info("关键词全文检索集合 {} 缺少 doc_key 字段，已删除重建", collection);
            }
            if (!exists) {
                createCollection(c);
                log.info("关键词全文检索集合 {} 已创建（分析器 {}，BM25 函数 + SPARSE_INVERTED_INDEX）", collection, analyzer);
            }
            c.loadCollection(LoadCollectionReq.builder().collectionName(collection).build());
            ready = true;
        }
    }

    private boolean hasDocKeyField(MilvusClientV2 c) {
        try {
            DescribeCollectionResp resp = c.describeCollection(
                    DescribeCollectionReq.builder().collectionName(collection).build());
            return resp != null && resp.getFieldNames() != null && resp.getFieldNames().contains("doc_key");
        } catch (Exception e) {
            log.warn("探测关键词全文集合字段失败，将按缺失处理: {}", e.getMessage());
            return false;
        }
    }

    private void createCollection(MilvusClientV2 c) {
        Map<String, Object> analyzerParams = new HashMap<>();
        analyzerParams.put("type", analyzer);
        CreateCollectionReq.CollectionSchema schema = CreateCollectionReq.CollectionSchema.builder()
                .fieldSchemaList(List.of(
                        CreateCollectionReq.FieldSchema.builder()
                                .name("chunk_id").dataType(DataType.VarChar).maxLength(128)
                                .isPrimaryKey(true).build(),
                        CreateCollectionReq.FieldSchema.builder()
                                .name("source").dataType(DataType.VarChar).maxLength(1024).build(),
                        CreateCollectionReq.FieldSchema.builder()
                                .name("doc_key").dataType(DataType.VarChar).maxLength(1024).build(),
                        CreateCollectionReq.FieldSchema.builder()
                                .name("chunk_index").dataType(DataType.Int64).build(),
                        CreateCollectionReq.FieldSchema.builder()
                                .name("text").dataType(DataType.VarChar).maxLength(65535)
                                .enableAnalyzer(true).analyzerParams(analyzerParams).build(),
                        CreateCollectionReq.FieldSchema.builder()
                                .name("sparse").dataType(DataType.SparseFloatVector).build()))
                .functionList(List.of(
                        CreateCollectionReq.Function.builder()
                                .name("bm25_text")
                                .functionType(FunctionType.BM25)
                                .inputFieldNames(List.of("text"))
                                .outputFieldNames(List.of("sparse"))
                                .build()))
                .build();
        c.createCollection(CreateCollectionReq.builder()
                .collectionName(collection).collectionSchema(schema).build());
        IndexParam indexParam = IndexParam.builder()
                .fieldName("sparse")
                .indexType(IndexParam.IndexType.SPARSE_INVERTED_INDEX)
                .metricType(IndexParam.MetricType.BM25)
                .build();
        c.createIndex(CreateIndexReq.builder()
                .collectionName(collection).indexParams(List.of(indexParam)).build());
    }

    /**
     * 写入/覆盖分片：按主键先去重删除再批量插入，保证同一分片不会重复累计 BM25 统计。
     */
    public void upsert(List<Chunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        ensureReady();
        List<Chunk> valid = new ArrayList<>(chunks.size());
        Set<String> ids = new LinkedHashSet<>();
        for (Chunk chunk : chunks) {
            if (chunk == null || chunk.id() == null || chunk.id().isBlank()) {
                continue;
            }
            valid.add(chunk);
            ids.add(chunk.id());
        }
        if (valid.isEmpty()) {
            return;
        }
        delete(ids);
        MilvusClientV2 c = client();
        for (int from = 0; from < valid.size(); from += INSERT_BATCH) {
            int to = Math.min(valid.size(), from + INSERT_BATCH);
            List<JsonObject> rows = new ArrayList<>(to - from);
            for (Chunk chunk : valid.subList(from, to)) {
                JsonObject row = new JsonObject();
                row.addProperty("chunk_id", chunk.id());
                row.addProperty("source", truncate(chunk.source() == null ? "" : chunk.source(), MAX_SOURCE_CHARS));
                row.addProperty("doc_key", truncate(chunk.docKey() == null ? "" : chunk.docKey(), MAX_DOC_KEY_CHARS));
                row.addProperty("chunk_index", (long) chunk.chunkIndex());
                String text = chunk.text() == null ? "" : chunk.text();
                row.addProperty("text", truncate(text, MAX_TEXT_CHARS));
                rows.add(row);
            }
            c.insert(InsertReq.builder().collectionName(collection).data(rows).build());
        }
    }

    /**
     * 按分片 id 批量删除（入库失败回滚、版本替换、彻底删除时调用）。
     */
    public void delete(Set<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        ensureReady();
        List<String> list = new ArrayList<>(ids);
        MilvusClientV2 c = client();
        for (int from = 0; from < list.size(); from += DELETE_BATCH) {
            int to = Math.min(list.size(), from + DELETE_BATCH);
            StringBuilder expr = new StringBuilder("chunk_id in [");
            for (int i = from; i < to; i++) {
                if (i > from) {
                    expr.append(", ");
                }
                expr.append('"').append(escape(list.get(i))).append('"');
            }
            expr.append(']');
            c.delete(DeleteReq.builder().collectionName(collection).filter(expr.toString()).build());
        }
    }

    /**
     * 服务端全文检索：返回按 BM25 分数降序的分片命中。
     *
     * @param queryText  查询文本（已含同义词扩展，空格分隔）
     * @param filterExpr 标量过滤表达式（如按 source 限定知识库范围），为空表示全库
     * @param limit      最多返回条数
     */
    public List<Hit> search(String queryText, String filterExpr, int limit) {
        if (queryText == null || queryText.isBlank() || limit <= 0) {
            return List.of();
        }
        ensureReady();
        SearchReq.SearchReqBuilder builder = SearchReq.builder()
                .collectionName(collection)
                .annsField("sparse")
                .data(List.of(new EmbeddedText(queryText)))
                .topK(limit)
                .outputFields(List.of("chunk_id"));
        if (filterExpr != null && !filterExpr.isBlank()) {
            builder.filter(filterExpr);
        }
        SearchResp resp = client().search(builder.build());
        if (resp == null || resp.getSearchResults() == null || resp.getSearchResults().isEmpty()) {
            return List.of();
        }
        List<Hit> hits = new ArrayList<>();
        for (SearchResp.SearchResult result : resp.getSearchResults().get(0)) {
            if (result == null) {
                continue;
            }
            Object id = result.getEntity() != null ? result.getEntity().get("chunk_id") : null;
            if (id == null) {
                id = result.getId();
            }
            if (id == null || String.valueOf(id).isBlank()) {
                continue;
            }
            double score = result.getScore() == null ? 0.0 : result.getScore();
            hits.add(new Hit(String.valueOf(id), score));
        }
        return hits;
    }

    /**
     * 读取集合内全部分片 id（启动/失效后做差异同步时使用）。
     */
    public Set<String> allIds() {
        ensureReady();
        Set<String> ids = new LinkedHashSet<>();
        MilvusClientV2 c = client();
        long offset = 0;
        final long pageSize = 1000;
        while (ids.size() < 100_000) {
            QueryResp resp = c.query(QueryReq.builder()
                    .collectionName(collection)
                    .filter("chunk_id != \"\"")
                    .outputFields(List.of("chunk_id"))
                    .limit(pageSize)
                    .offset(offset)
                    .build());
            List<QueryResp.QueryResult> results = resp == null ? null : resp.getQueryResults();
            if (results == null || results.isEmpty()) {
                break;
            }
            for (QueryResp.QueryResult result : results) {
                Map<String, Object> entity = result == null ? null : result.getEntity();
                Object id = entity == null ? null : entity.get("chunk_id");
                if (id != null && !String.valueOf(id).isBlank()) {
                    ids.add(String.valueOf(id));
                }
            }
            if (results.size() < pageSize) {
                break;
            }
            offset += results.size();
        }
        return ids;
    }

    @PreDestroy
    public void close() {
        MilvusClientV2 c = client;
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignore) {
                // ignore
            }
        }
    }

    private MilvusClientV2 client() {
        MilvusClientV2 c = client;
        if (c != null) {
            return c;
        }
        synchronized (lock) {
            if (client != null) {
                return client;
            }
            ConnectConfig.ConnectConfigBuilder builder = ConnectConfig.builder()
                    .uri("http://" + host + ":" + port);
            if (!username.isBlank()) {
                builder.username(username).password(password);
            }
            client = new MilvusClientV2(builder.build());
            return client;
        }
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String truncate(String text, int maxChars) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxChars) {
            return text;
        }
        int end = maxChars;
        if (end > 1 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }
}

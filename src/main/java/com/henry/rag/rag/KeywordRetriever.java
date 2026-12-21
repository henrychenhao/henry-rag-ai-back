package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import io.milvus.client.MilvusServiceClient;
import io.milvus.grpc.FieldData;
import io.milvus.grpc.QueryResults;
import io.milvus.param.ConnectParam;
import io.milvus.param.R;
import io.milvus.param.dml.QueryParam;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 关键词检索器：基于 Milvus 全文检索集合（{@link MilvusKeywordIndex}）召回字面精确的分片。
 *
 * <p>向量检索对语义近义表达更敏感，但对「第 12 条、A-102、5 元、人名」等字面精确词容易漏召回；
 * 关键词检索补充这一路召回，两路结果再做 RRF 融合。</p>
 *
 * <p>与旧实现（把全量分片拉进内存建 BM25 索引、按 TTL 全量重建）不同，现在：</p>
 * <ul>
 *   <li>查询直接走 Milvus 服务端 BM25 全文检索（中文分析器分词 + 稀疏倒排索引），
 *       不再依赖 JVM 内存里的全量索引，分片增长后内存与冷启动开销恒定；</li>
 *   <li>分片文本在入库 / 版本替换 / 彻底删除时写穿同步到关键词集合；
 *       应用启动时做一次「向量集合 vs 关键词集合」差异同步，补齐历史分片与写入失败的分片；</li>
 *   <li>召回后按 id 从向量集合取回分片（保证元数据与向量链路一致），
 *       再用 {@link KeywordTextBuilder#coverage(List, String)} 做查询词覆盖率过滤。</li>
 * </ul>
 *
 * <p>关键词链路任何异常都只记录日志并返回空结果，绝不影响向量检索主链路。</p>
 */
@Slf4j
@Component
public class KeywordRetriever {

    private static final int PAGE_SIZE = 1000;
    private static final int MAX_CHUNKS = 100_000;
    /** 全文检索候选放大倍数：先多召回，再按覆盖率过滤与截断 */
    private static final int CANDIDATE_MULTIPLIER = 3;
    private static final int MIN_CANDIDATES = 30;

    private final AliOssFileMapper aliOssFileMapper;
    private final MilvusKeywordIndex keywordIndex;
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String collection;
    private final String keywordCollection;

    private final Object lock = new Object();
    private volatile MilvusServiceClient client;
    private final AtomicBoolean syncNeeded = new AtomicBoolean(true);
    private final AtomicBoolean syncing = new AtomicBoolean(false);
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "keyword-index-sync");
        t.setDaemon(true);
        return t;
    });

    public KeywordRetriever(AliOssFileMapper aliOssFileMapper,
                            MilvusKeywordIndex keywordIndex,
                            @Value("${spring.ai.vectorstore.milvus.client.host:localhost}") String host,
                            @Value("${spring.ai.vectorstore.milvus.client.port:19530}") int port,
                            @Value("${spring.ai.vectorstore.milvus.client.username:}") String username,
                            @Value("${spring.ai.vectorstore.milvus.client.password:}") String password,
                            @Value("${spring.ai.vectorstore.milvus.collectionName:vector_store}") String collection,
                            @Value("${kb.rag.hybrid.keyword-collection:chunk_keyword}") String keywordCollection) {
        this.aliOssFileMapper = aliOssFileMapper;
        this.keywordIndex = keywordIndex;
        this.host = host == null || host.isBlank() ? "localhost" : host.strip();
        this.port = port;
        this.username = username == null ? "" : username.strip();
        this.password = password == null ? "" : password.strip();
        this.collection = collection == null || collection.isBlank() ? "vector_store" : collection;
        this.keywordCollection = keywordCollection == null || keywordCollection.isBlank()
                ? "chunk_keyword" : keywordCollection.strip();
    }

    /**
     * 启动后在后台做一次全量差异同步：历史分片补写进全文集合，已删除分片清理掉。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void onStartup() {
        syncNeeded.set(true);
        triggerSync();
    }

    /**
     * 关键词召回：返回携带 retrievalSource=keyword 与 bm25Score 的分片副本。
     * 访问授权 / 文档范围过滤下推到 Milvus 标量过滤（doc_key in [...]），与向量检索的范围一致；
     * scopeDocKeys 为 null 表示不限制范围，为空集合表示无任何授权文档（直接返回空）。
     */
    public List<Document> search(String query, Set<String> scopeDocKeys, int topK, double minCoverage) {
        if (query == null || query.isBlank() || topK <= 0) {
            return List.of();
        }
        if (scopeDocKeys != null && scopeDocKeys.isEmpty()) {
            return List.of();
        }
        List<String> queryTerms = KeywordTextBuilder.queryTerms(query);
        if (queryTerms.isEmpty()) {
            return List.of();
        }
        ensureSynced();
        String queryText = KeywordTextBuilder.buildQueryText(query);
        String filter = ScopeFilterBuilder.buildKeywordByDocKeys(scopeDocKeys);
        int limit = Math.max(MIN_CANDIDATES, topK * CANDIDATE_MULTIPLIER);
        List<MilvusKeywordIndex.Hit> hits = keywordIndex.search(queryText, filter, limit);
        if (hits == null || hits.isEmpty()) {
            return List.of();
        }
        List<String> hitIds = new ArrayList<>(hits.size());
        for (MilvusKeywordIndex.Hit hit : hits) {
            if (hit != null && hit.id() != null && !hit.id().isBlank()) {
                hitIds.add(hit.id());
            }
        }
        if (hitIds.isEmpty()) {
            return List.of();
        }
        Map<String, Document> docs = loadDocsByIds(hitIds);
        if (docs.isEmpty()) {
            return List.of();
        }
        double threshold = Math.max(0.0, Math.min(1.0, minCoverage));
        // 关键词链路总闸：用命中候选的并集词项近似知识库词表，问句词项（含同义词）命中率
        // 低于 min-coverage 时说明主题与知识库字面词项不相交，放弃关键词召回避免噪声
        Set<String> vocabulary = new HashSet<>();
        for (Document doc : docs.values()) {
            if (doc != null && doc.getText() != null) {
                vocabulary.addAll(ChineseTokenizer.tokenize(doc.getText()));
            }
        }
        if (!KeywordTextBuilder.vocabularyCoverage(queryTerms, vocabulary).meets(threshold)) {
            return List.of();
        }
        Set<String> scope = scopeDocKeys == null ? null : new HashSet<>(scopeDocKeys);
        List<Document> result = new ArrayList<>(Math.min(topK, docs.size()));
        for (MilvusKeywordIndex.Hit hit : hits) {
            if (result.size() >= topK) {
                break;
            }
            Document doc = docs.get(hit.id());
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            String docKey = docKeyOf(doc);
            if (scope != null && (docKey == null || !scope.contains(docKey))) {
                continue;
            }
            KeywordTextBuilder.Coverage coverage = KeywordTextBuilder.coverage(queryTerms, doc.getText());
            if (!coverage.meets(threshold)) {
                // 单分片命中比例不足（如只匹配到「工作」这类通用词）时不进入关键词候选，
                // 避免低相关分片凭 RRF 名次挤占精排候选与来源列表
                continue;
            }
            Map<String, Object> metadata = new HashMap<>(doc.getMetadata());
            metadata.put("retrievalSource", "keyword");
            metadata.put("bm25Score", hit.score());
            metadata.put("bm25MatchedTerms", coverage.matched());
            result.add(Document.builder()
                    .id(doc.getId())
                    .text(doc.getText())
                    .metadata(metadata)
                    .build());
        }
        return result;
    }

    /**
     * 写穿：新分片入库后同步写入全文检索集合。
     */
    public void indexChunks(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return;
        }
        try {
            List<MilvusKeywordIndex.Chunk> chunks = new ArrayList<>(docs.size());
            for (Document doc : docs) {
                if (doc == null || doc.getId() == null || doc.getId().isBlank()) {
                    continue;
                }
                chunks.add(new MilvusKeywordIndex.Chunk(doc.getId(), fileNameOf(doc), docKeyOf(doc),
                        chunkIndexOf(doc), doc.getText()));
            }
            if (!chunks.isEmpty()) {
                keywordIndex.upsert(chunks);
            }
        } catch (Exception e) {
            log.warn("写入关键词全文索引失败（将由后台同步补齐）: {}", e.getMessage());
            syncNeeded.set(true);
            triggerSync();
        }
    }

    /**
     * 写穿：分片删除（入库回滚 / 版本替换 / 彻底删除）后同步删除全文索引。
     */
    public void removeChunks(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        try {
            Set<String> valid = new HashSet<>();
            for (String id : ids) {
                if (id != null && !id.isBlank()) {
                    valid.add(id);
                }
            }
            if (!valid.isEmpty()) {
                keywordIndex.delete(valid);
            }
        } catch (Exception e) {
            log.warn("删除关键词全文索引失败（将由后台同步补齐）: {}", e.getMessage());
            syncNeeded.set(true);
            triggerSync();
        }
    }

    /**
     * 标记需要重新同步并异步执行差异同步（保留给旧调用方与人工修复场景）。
     */
    public void invalidate() {
        syncNeeded.set(true);
        triggerSync();
    }

    @PreDestroy
    public void close() {
        syncExecutor.shutdownNow();
        MilvusServiceClient c = client;
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignore) {
                // ignore
            }
        }
    }

    // ---------------------------------------------------------------------
    // 与向量集合的差异同步
    // ---------------------------------------------------------------------

    private void ensureSynced() {
        if (syncNeeded.get() && !syncing.get()) {
            triggerSync();
        }
    }

    private void triggerSync() {
        if (!syncing.compareAndSet(false, true)) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                doSync();
            } catch (Exception e) {
                log.warn("关键词全文索引同步失败（将在下次入库/启动时重试）: {}", e.getMessage());
            } finally {
                syncing.set(false);
            }
        }, syncExecutor);
    }

    private void doSync() {
        List<MilvusKeywordIndex.Chunk> chunks = loadAllChunks();
        Set<String> currentIds = new HashSet<>();
        for (MilvusKeywordIndex.Chunk chunk : chunks) {
            if (chunk != null && chunk.id() != null && !chunk.id().isBlank()) {
                currentIds.add(chunk.id());
            }
        }
        Set<String> indexedIds = keywordIndex.allIds();
        List<String> staleIds = new ArrayList<>();
        for (String id : indexedIds) {
            if (!currentIds.contains(id)) {
                staleIds.add(id);
            }
        }
        List<MilvusKeywordIndex.Chunk> missing = new ArrayList<>();
        for (MilvusKeywordIndex.Chunk chunk : chunks) {
            if (chunk == null || chunk.id() == null || chunk.id().isBlank()) {
                continue;
            }
            if (!indexedIds.contains(chunk.id())) {
                missing.add(chunk);
            }
        }
        if (!staleIds.isEmpty()) {
            keywordIndex.delete(new HashSet<>(staleIds));
        }
        if (!missing.isEmpty()) {
            keywordIndex.upsert(missing);
        }
        syncNeeded.set(false);
        log.info("关键词全文索引同步完成（{}）：向量集合 {} 个分片，新增 {}，清理 {}",
                keywordCollection, chunks.size(), missing.size(), staleIds.size());
    }

    private List<MilvusKeywordIndex.Chunk> loadAllChunks() {
        MilvusServiceClient c = client();
        Map<String, AliOssFile> fileByName = loadFiles();
        List<MilvusKeywordIndex.Chunk> chunks = new ArrayList<>();
        int offset = 0;
        while (chunks.size() < MAX_CHUNKS) {
            QueryParam param = QueryParam.newBuilder()
                    .withCollectionName(collection)
                    .withExpr("doc_id != \"\"")
                    .withOutFields(List.of("doc_id", "content", "metadata"))
                    .withLimit((long) PAGE_SIZE)
                    .withOffset((long) offset)
                    .build();
            R<QueryResults> response = c.query(param);
            if (response.getStatus() != R.Status.Success.getCode()) {
                throw new IllegalStateException("Milvus 查询失败: " + response.getMessage());
            }
            QueryResults data = response.getData();
            if (data == null) {
                break;
            }
            Map<String, FieldData> fields = new HashMap<>();
            for (FieldData field : data.getFieldsDataList()) {
                fields.put(field.getFieldName(), field);
            }
            FieldData idField = fields.get("doc_id");
            FieldData contentField = fields.get("content");
            FieldData metaField = fields.get("metadata");
            if (idField == null || contentField == null) {
                break;
            }
            int rows = idField.getScalars().getStringData().getDataCount();
            if (rows == 0) {
                break;
            }
            for (int i = 0; i < rows; i++) {
                String id = idField.getScalars().getStringData().getData(i);
                String content = contentField.getScalars().getStringData().getData(i);
                if (id == null || id.isBlank() || content == null || content.isBlank()) {
                    continue;
                }
                Map<String, Object> metadata = new HashMap<>();
                if (metaField != null && metaField.getScalars().hasJsonData()
                        && metaField.getScalars().getJsonData().getDataCount() > i) {
                    String json = metaField.getScalars().getJsonData().getData(i).toStringUtf8();
                    JSONObject obj = JSON.parseObject(json);
                    if (obj != null) {
                        metadata.putAll(obj);
                    }
                }
                String fileName = metadata.get("fileName") == null
                        ? (metadata.get("source") == null ? null : String.valueOf(metadata.get("source")))
                        : String.valueOf(metadata.get("fileName"));
                enrichWithFile(metadata, fileName, fileByName);
                String docKey = metadata.get("docKey") == null
                        ? DocVersioning.docKey(fileName) : String.valueOf(metadata.get("docKey"));
                chunks.add(new MilvusKeywordIndex.Chunk(id, fileName, docKey, chunkIndexOf(metadata), content));
            }
            offset += rows;
            if (rows < PAGE_SIZE) {
                break;
            }
        }
        return chunks;
    }

    /**
     * 按分片 id 从向量集合取回分片（正文 + 元数据），并补齐资料记录信息。
     */
    private Map<String, Document> loadDocsByIds(List<String> ids) {
        Map<String, Document> result = new LinkedHashMap<>();
        if (ids == null || ids.isEmpty()) {
            return result;
        }
        MilvusServiceClient c = client();
        Map<String, AliOssFile> fileByName = loadFiles();
        List<String> uniqueIds = new ArrayList<>(new java.util.LinkedHashSet<>(ids));
        final int batch = 100;
        for (int from = 0; from < uniqueIds.size(); from += batch) {
            int to = Math.min(uniqueIds.size(), from + batch);
            StringBuilder expr = new StringBuilder("doc_id in [");
            for (int i = from; i < to; i++) {
                if (i > from) {
                    expr.append(", ");
                }
                expr.append('"').append(escape(uniqueIds.get(i))).append('"');
            }
            expr.append(']');
            QueryParam param = QueryParam.newBuilder()
                    .withCollectionName(collection)
                    .withExpr(expr.toString())
                    .withOutFields(List.of("doc_id", "content", "metadata"))
                    .withLimit((long) (to - from))
                    .build();
            R<QueryResults> response = c.query(param);
            if (response.getStatus() != R.Status.Success.getCode()) {
                log.warn("按 id 取回向量分片失败: {}", response.getMessage());
                return result;
            }
            QueryResults data = response.getData();
            if (data == null) {
                continue;
            }
            Map<String, FieldData> fields = new HashMap<>();
            for (FieldData field : data.getFieldsDataList()) {
                fields.put(field.getFieldName(), field);
            }
            FieldData idField = fields.get("doc_id");
            FieldData contentField = fields.get("content");
            FieldData metaField = fields.get("metadata");
            if (idField == null || contentField == null) {
                continue;
            }
            int rows = idField.getScalars().getStringData().getDataCount();
            for (int i = 0; i < rows; i++) {
                String id = idField.getScalars().getStringData().getData(i);
                String content = contentField.getScalars().getStringData().getData(i);
                if (id == null || id.isBlank() || content == null || content.isBlank()) {
                    continue;
                }
                Map<String, Object> metadata = new HashMap<>();
                if (metaField != null && metaField.getScalars().hasJsonData()
                        && metaField.getScalars().getJsonData().getDataCount() > i) {
                    String json = metaField.getScalars().getJsonData().getData(i).toStringUtf8();
                    JSONObject obj = JSON.parseObject(json);
                    if (obj != null) {
                        metadata.putAll(obj);
                    }
                }
                String fileName = fileNameOf(metadata);
                enrichWithFile(metadata, fileName, fileByName);
                metadata.putIfAbsent("fileName", fileName == null ? "" : fileName);
                result.put(id, Document.builder().id(id).text(content).metadata(metadata).build());
            }
        }
        return result;
    }

    private void enrichWithFile(Map<String, Object> metadata, String fileName, Map<String, AliOssFile> fileByName) {
        if (fileName == null || fileName.isBlank()) {
            return;
        }
        metadata.putIfAbsent("fileName", fileName);
        AliOssFile file = fileByName.get(fileName);
        if (file != null && file.getId() != null) {
            metadata.putIfAbsent("fileId", String.valueOf(file.getId()));
            if (file.getDocKey() != null) {
                metadata.putIfAbsent("docKey", file.getDocKey());
            }
            if (file.getVersion() != null) {
                metadata.putIfAbsent("version", file.getVersion());
            }
        }
    }

    /**
     * 文件名 → 资料记录：优先取生效中的版本，旧版本向量即使尚未清理也能补到正确 fileId。
     */
    private Map<String, AliOssFile> loadFiles() {
        Map<String, AliOssFile> map = new HashMap<>();
        try {
            List<AliOssFile> files = aliOssFileMapper.selectList(new LambdaQueryWrapper<>());
            if (files != null) {
                for (AliOssFile file : files) {
                    if (file == null || file.getFileName() == null) {
                        continue;
                    }
                    AliOssFile existing = map.get(file.getFileName());
                    if (existing == null || prefer(file, existing)) {
                        map.put(file.getFileName(), file);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("加载资料清单失败（关键词召回将依赖向量 metadata 中的 fileId）: {}", e.getMessage());
        }
        return map;
    }

    private static boolean prefer(AliOssFile candidate, AliOssFile current) {
        boolean candActive = DocLifecyclePolicy.isActive(candidate);
        boolean currActive = DocLifecyclePolicy.isActive(current);
        if (candActive != currActive) {
            return candActive;
        }
        int cv = candidate.getVersion() == null ? 1 : candidate.getVersion();
        int ov = current.getVersion() == null ? 1 : current.getVersion();
        if (cv != ov) {
            return cv > ov;
        }
        int ci = candidate.getId() == null ? Integer.MIN_VALUE : candidate.getId();
        int oi = current.getId() == null ? Integer.MIN_VALUE : current.getId();
        return ci > oi;
    }

    private MilvusServiceClient client() {
        MilvusServiceClient c = client;
        if (c != null) {
            return c;
        }
        synchronized (lock) {
            if (client != null) {
                return client;
            }
            ConnectParam.Builder builder = ConnectParam.newBuilder().withHost(host).withPort(port);
            if (!username.isBlank()) {
                builder.withAuthorization(username, password);
            }
            client = new MilvusServiceClient(builder.build());
            return client;
        }
    }

    static String fileNameOf(Document doc) {
        if (doc == null || doc.getMetadata() == null) {
            return null;
        }
        return fileNameOf(doc.getMetadata());
    }

    private static String docKeyOf(Document doc) {
        if (doc == null) {
            return null;
        }
        Map<String, Object> metadata = doc.getMetadata();
        if (metadata != null && metadata.get("docKey") != null) {
            String key = String.valueOf(metadata.get("docKey"));
            if (!key.isBlank()) {
                return DocVersioning.docKey(key);
            }
        }
        return DocVersioning.docKey(fileNameOf(doc));
    }

    private static String fileNameOf(Map<String, Object> metadata) {
        if (metadata == null) {
            return null;
        }
        Object name = metadata.get("fileName");
        if (name == null) {
            name = metadata.get("source");
        }
        return name == null ? null : String.valueOf(name);
    }

    private static int chunkIndexOf(Document doc) {
        return doc == null ? -1 : chunkIndexOf(doc.getMetadata());
    }

    private static int chunkIndexOf(Map<String, Object> metadata) {
        if (metadata == null) {
            return -1;
        }
        Object value = metadata.get("chunkIndex");
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(String.valueOf(value).strip());
            } catch (NumberFormatException ignore) {
                return -1;
            }
        }
        return -1;
    }

    private static String escape(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}

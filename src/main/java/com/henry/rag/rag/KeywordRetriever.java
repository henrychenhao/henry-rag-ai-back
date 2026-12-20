package com.henry.rag.rag;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.utils.DocLifecyclePolicy;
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
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 关键词检索器：从 Milvus 读取全部分片正文，构建内存 BM25 索引并按问题召回。
 *
 * <p>向量检索对语义近义表达更敏感，但对「第 12 条、A-102、5 元、人名」等字面精确词容易漏召回；
 * 关键词检索补充这一路召回，两路结果再做 RRF 融合。</p>
 *
 * <p>索引惰性构建并缓存（默认 60 秒过期，入库/替换/彻底删除时主动失效），
 * Milvus 查询失败时沿用旧快照或返回空结果，绝不影响主链路。</p>
 */
@Slf4j
@Component
public class KeywordRetriever {

    private static final long RETRY_DELAY_MS = 15_000;
    private static final int PAGE_SIZE = 1000;
    private static final int MAX_CHUNKS = 20_000;

    private final AliOssFileMapper aliOssFileMapper;
    private final String host;
    private final int port;
    private final String username;
    private final String password;
    private final String collection;
    private final long refreshMs;

    private final Object lock = new Object();
    private volatile MilvusServiceClient client;
    private volatile Snapshot snapshot;
    private volatile long lastAttemptAt;

    public KeywordRetriever(AliOssFileMapper aliOssFileMapper,
                            @Value("${spring.ai.vectorstore.milvus.client.host:localhost}") String host,
                            @Value("${spring.ai.vectorstore.milvus.client.port:19530}") int port,
                            @Value("${spring.ai.vectorstore.milvus.client.username:}") String username,
                            @Value("${spring.ai.vectorstore.milvus.client.password:}") String password,
                            @Value("${spring.ai.vectorstore.milvus.collectionName:vector_store}") String collection,
                            @Value("${kb.rag.hybrid.refresh-ms:60000}") long refreshMs) {
        this.aliOssFileMapper = aliOssFileMapper;
        this.host = host == null || host.isBlank() ? "localhost" : host.strip();
        this.port = port;
        this.username = username == null ? "" : username.strip();
        this.password = password == null ? "" : password.strip();
        this.collection = collection == null || collection.isBlank() ? "vector_store" : collection;
        this.refreshMs = Math.max(5_000, refreshMs);
    }

    /**
     * 关键词召回：返回携带 retrievalSource=keyword 与 bm25Score 的分片副本。
     * 范围过滤在关键词命中后按文件名执行，保证与向量检索的范围一致。
     */
    public List<Document> search(String query, List<String> scopeFiles, int topK, double minCoverage) {
        if (query == null || query.isBlank() || topK <= 0) {
            return List.of();
        }
        Snapshot snap = snapshot();
        if (snap.index.size() == 0) {
            return List.of();
        }
        List<Bm25Index.Hit> hits = snap.index.search(query, topK, minCoverage);
        if (hits.isEmpty()) {
            return List.of();
        }
        Set<String> scope = scopeFiles == null || scopeFiles.isEmpty() ? null : new HashSet<>(scopeFiles);
        List<Document> result = new ArrayList<>(hits.size());
        for (Bm25Index.Hit hit : hits) {
            Document doc = snap.byId.get(hit.id());
            if (doc == null) {
                continue;
            }
            String fileName = fileNameOf(doc);
            if (scope != null && (fileName == null || !scope.contains(fileName))) {
                continue;
            }
            Map<String, Object> metadata = new HashMap<>(doc.getMetadata());
            metadata.put("retrievalSource", "keyword");
            metadata.put("bm25Score", hit.score());
            metadata.put("bm25MatchedTerms", hit.matchedTerms());
            result.add(Document.builder()
                    .id(doc.getId())
                    .text(doc.getText())
                    .metadata(metadata)
                    .build());
        }
        return result;
    }

    /**
     * 主动失效缓存：入库新分片、旧版本向量清理、彻底删除后调用。
     */
    public void invalidate() {
        snapshot = null;
        lastAttemptAt = 0;
    }

    @PreDestroy
    public void close() {
        MilvusServiceClient c = client;
        if (c != null) {
            try {
                c.close();
            } catch (Exception ignore) {
                // ignore
            }
        }
    }

    private Snapshot snapshot() {
        long now = System.currentTimeMillis();
        Snapshot current = snapshot;
        if (current != null && now - current.builtAt() <= refreshMs) {
            return current;
        }
        if (current == null && lastAttemptAt > 0 && now - lastAttemptAt < RETRY_DELAY_MS) {
            return Snapshot.EMPTY;
        }
        synchronized (lock) {
            now = System.currentTimeMillis();
            current = snapshot;
            if (current != null && now - current.builtAt() <= refreshMs) {
                return current;
            }
            lastAttemptAt = now;
            try {
                Snapshot fresh = load();
                snapshot = fresh;
                return fresh;
            } catch (Exception e) {
                log.warn("关键词索引构建失败（将在大约 {} 秒后重试）: {}", RETRY_DELAY_MS / 1000, e.getMessage());
                if (current != null) {
                    // 保留旧快照，但缩短下一次重试间隔
                    Snapshot stale = new Snapshot(current.docs(), current.byId(), current.index(),
                            now - refreshMs + RETRY_DELAY_MS);
                    snapshot = stale;
                    return stale;
                }
                return Snapshot.EMPTY;
            }
        }
    }

    private Snapshot load() {
        MilvusServiceClient c = client();
        Map<String, AliOssFile> fileByName = loadFiles();
        List<Document> docs = new ArrayList<>();
        int offset = 0;
        while (docs.size() < MAX_CHUNKS) {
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
                if (fileName != null && !fileName.isBlank()) {
                    metadata.put("fileName", fileName);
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
                docs.add(Document.builder().id(id).text(content).metadata(metadata).build());
            }
            offset += rows;
            if (rows < PAGE_SIZE) {
                break;
            }
        }
        Map<String, Document> byId = new LinkedHashMap<>();
        for (Document doc : docs) {
            byId.put(doc.getId(), doc);
        }
        Bm25Index index = Bm25Index.build(docs);
        log.info("关键词索引已构建：{} 个分片", docs.size());
        return new Snapshot(List.copyOf(docs), byId, index, System.currentTimeMillis());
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
        Object name = doc.getMetadata().get("fileName");
        if (name == null) {
            name = doc.getMetadata().get("source");
        }
        return name == null ? null : String.valueOf(name);
    }

    private record Snapshot(List<Document> docs, Map<String, Document> byId, Bm25Index index, long builtAt) {
        static final Snapshot EMPTY = new Snapshot(List.of(), Map.of(),
                Bm25Index.fromTokens(Map.of()), System.currentTimeMillis());
    }
}

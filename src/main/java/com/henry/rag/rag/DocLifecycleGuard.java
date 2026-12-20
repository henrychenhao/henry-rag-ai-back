package com.henry.rag.rag;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.utils.DocLifecyclePolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 检索结果有效性过滤：把已下线（SUPERSEDED / EXPIRED / ARCHIVED）或已超过失效时间的资料分片
 * 从召回结果中剔除，保证向量问答、Map-Reduce、Tool Calling 以及结构化查询都只使用生效资料。
 *
 * <p>优先按向量元数据里的 fileId 查库判定；历史向量缺 fileId 时按 source 文件名回退
 * （同名文件全部版本均失效时才过滤）。查库异常时按原结果返回，避免影响正常问答。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DocLifecycleGuard {

    private final AliOssFileMapper aliOssFileMapper;

    public List<Document> keepActive(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return docs == null ? List.of() : docs;
        }
        Date now = new Date();
        try {
            Set<Integer> fileIds = new LinkedHashSet<>();
            Set<String> namesWithoutId = new LinkedHashSet<>();
            for (Document doc : docs) {
                Long fileId = parseFileId(doc);
                if (fileId != null) {
                    fileIds.add(fileId.intValue());
                } else {
                    String source = sourceOf(doc);
                    if (source != null && !source.isBlank()) {
                        namesWithoutId.add(source);
                    }
                }
            }

            Set<Integer> blockedIds = new HashSet<>();
            if (!fileIds.isEmpty()) {
                List<AliOssFile> rows = aliOssFileMapper.selectBatchIds(fileIds);
                if (rows != null) {
                    for (AliOssFile file : rows) {
                        if (!DocLifecyclePolicy.isActive(file, now)) {
                            blockedIds.add(file.getId());
                        }
                    }
                }
            }

            Set<String> blockedNames = new HashSet<>();
            if (!namesWithoutId.isEmpty()) {
                List<AliOssFile> rows = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                        .in(AliOssFile::getFileName, namesWithoutId));
                if (rows != null && !rows.isEmpty()) {
                    Map<String, Boolean> anyActive = new HashMap<>();
                    for (AliOssFile file : rows) {
                        String name = file.getFileName();
                        if (name == null) {
                            continue;
                        }
                        boolean active = DocLifecyclePolicy.isActive(file, now);
                        Boolean prev = anyActive.get(name);
                        anyActive.put(name, prev == null ? active : (prev || active));
                    }
                    for (Map.Entry<String, Boolean> entry : anyActive.entrySet()) {
                        if (!Boolean.TRUE.equals(entry.getValue())) {
                            blockedNames.add(entry.getKey());
                        }
                    }
                }
            }

            if (blockedIds.isEmpty() && blockedNames.isEmpty()) {
                return docs;
            }
            List<Document> result = new ArrayList<>(docs.size());
            for (Document doc : docs) {
                Long fileId = parseFileId(doc);
                if (fileId != null) {
                    if (!blockedIds.contains(fileId.intValue())) {
                        result.add(doc);
                    }
                } else {
                    String source = sourceOf(doc);
                    if (source == null || !blockedNames.contains(source)) {
                        result.add(doc);
                    }
                }
            }
            return result;
        } catch (Exception e) {
            log.warn("过滤失效资料分片失败，按原召回结果返回: {}", e.getMessage());
            return docs;
        }
    }

    private static Long parseFileId(Document doc) {
        if (doc == null || doc.getMetadata() == null) {
            return null;
        }
        Object value = doc.getMetadata().get("fileId");
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String sourceOf(Document doc) {
        if (doc == null || doc.getMetadata() == null) {
            return null;
        }
        Map<String, Object> metadata = doc.getMetadata();
        Object source = metadata.get("source");
        if (source == null) {
            source = metadata.get("fileName");
        }
        return source == null ? null : String.valueOf(source);
    }
}

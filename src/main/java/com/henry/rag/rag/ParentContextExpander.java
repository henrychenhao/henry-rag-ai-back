package com.henry.rag.rag;

import org.springframework.ai.document.Document;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 父分片上下文展开（small-to-big）：检索与精排仍以「小而精确」的子分片为单位，
 * 进入生成上下文前把命中子分片替换为同一父分片（相邻若干子分片组成的更大上下文）。
 *
 * <p>规则：</p>
 * <ul>
 *   <li>分片元数据带 {@code parentContent} 时，用父分片正文替换子分片正文，
 *       让模型看到前后相邻条款/段落，减少「只看到半句结论」的答非所问；</li>
 *   <li>同一父分片被多个子分片命中时只保留排名最靠前的一条，避免上下文重复与引用重复；</li>
 *   <li>引用编号对应的 chunkIndex 改为父分片的起始子分片序号，便于前端显示「第 N 片起」与原文定位；</li>
 *   <li>历史分片（无 parentContent 元数据）原样返回，保持向后兼容。</li>
 * </ul>
 */
public final class ParentContextExpander {

    public static final String META_PARENT_CONTENT = "parentContent";
    public static final String META_PARENT_INDEX = "parentIndex";
    public static final String META_PARENT_START_CHUNK = "parentStartChunk";
    /** 记录命中子分片原来的序号（展开后 chunkIndex 已改为父分片起始序号） */
    public static final String META_EXPANDED_FROM_CHUNK = "expandedFromChunk";
    public static final String META_PARENT_EXPANDED = "parentExpanded";

    private ParentContextExpander() {
    }

    public static List<Document> expand(List<Document> docs) {
        if (docs == null || docs.isEmpty()) {
            return docs == null ? List.of() : docs;
        }
        List<Document> result = new ArrayList<>(docs.size());
        Set<String> seenParents = new HashSet<>();
        for (Document doc : docs) {
            if (doc == null || doc.getText() == null || doc.getText().isBlank()) {
                continue;
            }
            Map<String, Object> metadata = doc.getMetadata();
            String parentContent = metadata == null ? null : asString(metadata.get(META_PARENT_CONTENT));
            Object parentIndexValue = metadata == null ? null : metadata.get(META_PARENT_INDEX);
            if (parentContent == null || parentContent.isBlank() || !(parentIndexValue instanceof Number parentIndexNumber)) {
                result.add(doc);
                continue;
            }
            if (parentContent.length() < doc.getText().length()) {
                // 父分片未覆盖子分片正文（历史异常数据）时保留子分片本身，避免丢失命中内容
                result.add(doc);
                continue;
            }
            String key = parentKey(doc, parentIndexNumber.intValue());
            if (!seenParents.add(key)) {
                continue;
            }
            Map<String, Object> expandedMetadata = new LinkedHashMap<>(metadata);
            if (metadata.get("chunkIndex") instanceof Number childIndex) {
                expandedMetadata.put(META_EXPANDED_FROM_CHUNK, childIndex.intValue());
            }
            if (metadata.get(META_PARENT_START_CHUNK) instanceof Number startChunk) {
                expandedMetadata.put("chunkIndex", startChunk.intValue());
            }
            expandedMetadata.put(META_PARENT_EXPANDED, true);
            result.add(Document.builder()
                    .id(doc.getId())
                    .text(parentContent)
                    .metadata(expandedMetadata)
                    .score(doc.getScore())
                    .build());
        }
        return result;
    }

    private static String parentKey(Document doc, int parentIndex) {
        Map<String, Object> metadata = doc.getMetadata();
        String fileId = metadata == null ? null : asString(metadata.get("fileId"));
        if (fileId == null || fileId.isBlank()) {
            fileId = metadata == null ? null : asString(metadata.get("fileName"));
            if (fileId == null || fileId.isBlank()) {
                fileId = metadata == null ? null : asString(metadata.get("source"));
            }
        }
        if (fileId == null || fileId.isBlank()) {
            fileId = doc.getId() == null ? "" : doc.getId();
        }
        return fileId + "#" + parentIndex;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }
}

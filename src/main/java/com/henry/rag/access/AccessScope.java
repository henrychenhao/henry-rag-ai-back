package com.henry.rag.access;

import com.henry.rag.utils.DocVersioning;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 一次请求解析出的有效访问范围。
 *
 * <p>admin=true 表示不受文档限制（管理员或系统内部调用，如评估任务）；
 * 普通用户仅能访问 docKeys 中的逻辑文档。docKeys 为空表示没有任何授权文档，
 * 所有检索链路必须直接返回空结果，绝不能退化为「不限范围」。</p>
 */
public record AccessScope(Long userId, boolean admin, Set<String> docKeys) {

    public AccessScope {
        docKeys = docKeys == null ? Collections.emptySet() : Collections.unmodifiableSet(new LinkedHashSet<>(docKeys));
    }

    public static AccessScope systemAdmin() {
        return new AccessScope(null, true, Set.of());
    }

    public boolean canAccess(String docKey) {
        if (admin) {
            return true;
        }
        String normalized = DocVersioning.docKey(docKey);
        return normalized != null && docKeys.contains(normalized);
    }

    public boolean isEmpty() {
        return !admin && docKeys.isEmpty();
    }
}

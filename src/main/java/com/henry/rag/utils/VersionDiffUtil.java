package com.henry.rag.utils;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

/**
 * 版本正文行级对比（LCS）：忽略空行与行首尾空白，输出带上下文的增删改片段。
 */
public final class VersionDiffUtil {

    public static final String TYPE_ADD = "add";
    public static final String TYPE_DEL = "del";
    public static final String TYPE_EQUAL = "equal";
    public static final String TYPE_GAP = "gap";

    /** 单侧最多参与对比的非空行数，避免超大文档对比卡顿 */
    public static final int MAX_LINES = 1500;
    /** 变更处前后保留的相同行数 */
    public static final int CONTEXT_LINES = 2;

    private VersionDiffUtil() {
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class DiffLine {
        /** add 新增 / del 删除 / equal 未变 / gap 省略的相同内容 */
        private String type;
        private Integer oldLine;
        private Integer newLine;
        private String text;
    }

    @Data
    @Builder
    public static class DiffResult {
        private List<DiffLine> lines;
        private int added;
        private int removed;
        private int unchanged;
        private boolean identical;
        private boolean truncated;
    }

    public static DiffResult diff(String oldText, String newText) {
        return diff(oldText, newText, MAX_LINES, CONTEXT_LINES);
    }

    public static DiffResult diff(String oldText, String newText, int maxLines, int context) {
        List<String> oldLines = normalizeLines(oldText);
        List<String> newLines = normalizeLines(newText);
        boolean truncated = false;
        if (maxLines > 0 && oldLines.size() > maxLines) {
            oldLines = new ArrayList<>(oldLines.subList(0, maxLines));
            truncated = true;
        }
        if (maxLines > 0 && newLines.size() > maxLines) {
            newLines = new ArrayList<>(newLines.subList(0, maxLines));
            truncated = true;
        }

        int n = oldLines.size();
        int m = newLines.size();
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = oldLines.get(i).equals(newLines.get(j))
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }

        List<DiffLine> raw = new ArrayList<>(n + m);
        int i = 0;
        int j = 0;
        int added = 0;
        int removed = 0;
        int unchanged = 0;
        while (i < n && j < m) {
            if (oldLines.get(i).equals(newLines.get(j))) {
                raw.add(new DiffLine(TYPE_EQUAL, i + 1, j + 1, oldLines.get(i)));
                unchanged++;
                i++;
                j++;
            } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
                raw.add(new DiffLine(TYPE_DEL, i + 1, null, oldLines.get(i)));
                removed++;
                i++;
            } else {
                raw.add(new DiffLine(TYPE_ADD, null, j + 1, newLines.get(j)));
                added++;
                j++;
            }
        }
        while (i < n) {
            raw.add(new DiffLine(TYPE_DEL, i + 1, null, oldLines.get(i)));
            removed++;
            i++;
        }
        while (j < m) {
            raw.add(new DiffLine(TYPE_ADD, null, j + 1, newLines.get(j)));
            added++;
            j++;
        }

        boolean identical = added == 0 && removed == 0;
        return DiffResult.builder()
                .lines(identical ? List.of() : collapse(raw, context))
                .added(added)
                .removed(removed)
                .unchanged(unchanged)
                .identical(identical)
                .truncated(truncated)
                .build();
    }

    /**
     * 折叠远离变更的相同行：只保留变更处前后 context 行，其余合并为一条 gap 提示。
     */
    private static List<DiffLine> collapse(List<DiffLine> raw, int context) {
        int size = raw.size();
        int ctx = Math.max(0, context);
        boolean[] keep = new boolean[size];
        for (int k = 0; k < size; k++) {
            if (!TYPE_EQUAL.equals(raw.get(k).getType())) {
                int from = Math.max(0, k - ctx);
                int to = Math.min(size - 1, k + ctx);
                for (int t = from; t <= to; t++) {
                    keep[t] = true;
                }
            }
        }
        List<DiffLine> out = new ArrayList<>();
        int k = 0;
        while (k < size) {
            if (keep[k]) {
                out.add(raw.get(k));
                k++;
                continue;
            }
            int start = k;
            while (k < size && !keep[k]) {
                k++;
            }
            out.add(new DiffLine(TYPE_GAP, null, null, "省略 " + (k - start) + " 行未变化内容"));
        }
        return out;
    }

    private static List<String> normalizeLines(String text) {
        List<String> lines = new ArrayList<>();
        if (text == null) {
            return lines;
        }
        String normalized = text.replace("\r\n", "\n").replace('\r', '\n');
        for (String raw : normalized.split("\n")) {
            String trimmed = raw.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        return lines;
    }
}

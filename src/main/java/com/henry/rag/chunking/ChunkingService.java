package com.henry.rag.chunking;

import com.henry.rag.transformer.ClassSectionTransformer;
import org.springframework.ai.document.Document;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 知识库文档分片服务：按使用人选择的策略把文档切成片段。
 *
 * <p>所有策略都会先执行 {@link ClassSectionTransformer} 名单改写，
 * 保证花名册类文档在任意切分策略下学生行都自带班级归属。</p>
 */
@Service
public class ChunkingService {

    /** 递归切分的分隔符优先级：段落 > 换行 > 句末标点 > 分句标点 > 空格 > 字符 */
    private static final List<String> RECURSIVE_SEPARATORS = List.of(
            "\n\n", "\n", "。", "！", "？", "；", ". ", "! ", "? ", "; ", "，", ", ", " ");

    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("[。！？!?；;]+|\\.(?=\\s|$)|\\n+");

    private static final Pattern MARKDOWN_HEADING = Pattern.compile("^#{1,6}\\s+\\S.*");

    private static final Pattern CHAPTER_HEADING =
            Pattern.compile("^第[零〇一二三四五六七八九十百千万两\\d]+[章节篇部].*");

    private final ClassSectionTransformer classSectionTransformer;

    public ChunkingService(ClassSectionTransformer classSectionTransformer) {
        this.classSectionTransformer = classSectionTransformer;
    }

    /**
     * 切分多个文档，保留原始 Document 元数据并补充 chunkIndex / chunkStrategy。
     */
    public List<Document> split(List<Document> documents, ChunkingOptions options) {
        ChunkingOptions opt = options == null ? new ChunkingOptions() : options;
        opt.validate();
        if (documents == null || documents.isEmpty()) {
            return List.of();
        }
        ChunkingStrategy strategy = opt.strategyEnum();
        List<Document> rewritten = classSectionTransformer.apply(documents);

        List<Document> result = new ArrayList<>();
        int index = 0;
        for (Document document : rewritten) {
            String text = document.getText();
            if (text == null || text.isBlank()) {
                continue;
            }
            List<String> pieces = splitText(text, opt);
            Map<String, Object> baseMetadata = document.getMetadata();
            for (String piece : pieces) {
                String content = piece.strip();
                if (content.isEmpty()) {
                    continue;
                }
                Map<String, Object> metadata = baseMetadata == null ? new HashMap<>() : new HashMap<>(baseMetadata);
                metadata.put("chunkIndex", index);
                metadata.put("chunkStrategy", strategy.name());
                result.add(new Document(content, metadata));
                index++;
            }
        }
        return result;
    }

    /**
     * 纯文本切分，返回非空片段列表。
     */
    public List<String> splitText(String text, ChunkingOptions options) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        ChunkingOptions opt = options == null ? new ChunkingOptions() : options;
        opt.validate();
        ChunkingStrategy strategy = opt.strategyEnum();
        int size = opt.sizeValue();
        int overlap = opt.overlapValue();
        String normalized = normalize(text);
        if (normalized.isEmpty()) {
            return List.of();
        }

        List<String> chunks = switch (strategy) {
            case DEFAULT_TOKEN -> splitByToken(normalized, size);
            case FIXED_SIZE -> splitFixed(normalized, size, overlap);
            case RECURSIVE -> splitRecursive(normalized, size, overlap);
            case PARAGRAPH -> splitParagraph(normalized, size, overlap);
            case SENTENCE -> splitSentence(normalized, size, overlap);
            case HEADING -> splitHeading(normalized, size, overlap);
        };
        return chunks.stream().map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    // ---------------------------------------------------------------------
    // 文本预处理
    // ---------------------------------------------------------------------

    private static String normalize(String text) {
        String t = text.replace("\r\n", "\n").replace('\r', '\n')
                .replace('\u00A0', ' ')
                .replace("\u200B", "")
                .replace("\uFEFF", "");
        t = t.replaceAll("\\n{3,}", "\n\n");
        return t.strip();
    }

    // ---------------------------------------------------------------------
    // 策略 1：Spring AI 原生 Token 分片
    // ---------------------------------------------------------------------

    private List<String> splitByToken(String text, int chunkSize) {
        int minChunkSizeChars = Math.max(1, Math.min(350, chunkSize / 2));
        TokenTextSplitter splitter = new TokenTextSplitter(chunkSize, minChunkSizeChars, 5, 10000, true);
        List<Document> docs = splitter.apply(List.of(new Document(text)));
        return docs.stream()
                .map(Document::getText)
                .filter(s -> s != null && !s.isBlank())
                .toList();
    }

    // ---------------------------------------------------------------------
    // 策略 2：固定长度（带字符重叠）
    // ---------------------------------------------------------------------

    private List<String> splitFixed(String text, int size, int overlap) {
        List<String> chunks = new ArrayList<>();
        int len = text.length();
        int start = 0;
        while (start < len) {
            int end = Math.min(len, start + size);
            if (end < len && end - start > 1 && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            if (end > start) {
                chunks.add(text.substring(start, end));
            }
            if (end >= len) {
                break;
            }
            int next = end - overlap;
            start = Math.max(next, start + 1);
        }
        return chunks;
    }

    // ---------------------------------------------------------------------
    // 策略 3：递归分隔符
    // ---------------------------------------------------------------------

    private List<String> splitRecursive(String text, int size, int overlap) {
        List<String> units = splitToUnits(text, 0, size);
        return mergeUnits(units, size, overlap, "");
    }

    /**
     * 递归按分隔符拆成不超过 maxSize 的原子单元（分隔符保留在单元末尾）。
     */
    private List<String> splitToUnits(String text, int separatorIndex, int maxSize) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (text.length() <= maxSize) {
            return List.of(text);
        }
        if (separatorIndex >= RECURSIVE_SEPARATORS.size()) {
            return hardSplit(text, maxSize);
        }
        String separator = RECURSIVE_SEPARATORS.get(separatorIndex);
        List<String> parts = splitKeepingSeparator(text, separator);
        if (parts.size() <= 1) {
            return splitToUnits(text, separatorIndex + 1, maxSize);
        }
        List<String> units = new ArrayList<>();
        for (String part : parts) {
            if (part.length() <= maxSize) {
                units.add(part);
            } else {
                units.addAll(splitToUnits(part, separatorIndex + 1, maxSize));
            }
        }
        return units;
    }

    private static List<String> splitKeepingSeparator(String text, String separator) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        int idx;
        while ((idx = text.indexOf(separator, start)) != -1) {
            int end = idx + separator.length();
            parts.add(text.substring(start, end));
            start = end;
        }
        if (start < text.length()) {
            parts.add(text.substring(start));
        }
        return parts;
    }

    private List<String> hardSplit(String text, int maxSize) {
        List<String> parts = new ArrayList<>();
        int len = text.length();
        int start = 0;
        while (start < len) {
            int end = Math.min(len, start + maxSize);
            if (end < len && end - start > 1 && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            parts.add(text.substring(start, Math.max(end, start + 1)));
            start = Math.max(end, start + 1);
        }
        return parts;
    }

    /**
     * 把原子单元合并为不超过 maxSize 的分片，相邻分片之间携带 overlap 长度的上文尾巴。
     */
    private List<String> mergeUnits(List<String> units, int maxSize, int overlap, String joiner) {
        List<String> cleaned = units.stream().filter(u -> u != null && !u.isBlank()).toList();
        if (cleaned.isEmpty()) {
            return List.of();
        }
        String join = joiner == null ? "" : joiner;
        List<String> chunks = new ArrayList<>();
        int index = 0;
        String prevTail = "";
        while (index < cleaned.size()) {
            StringBuilder sb = new StringBuilder();
            boolean hasContent = false;
            if (overlap > 0 && !prevTail.isEmpty()) {
                sb.append(prevTail);
            }
            int start = index;
            while (index < cleaned.size()) {
                String unit = cleaned.get(index);
                boolean needJoiner = (hasContent || sb.length() > 0) && !join.isEmpty();
                int added = unit.length() + (needJoiner ? join.length() : 0);
                if (sb.length() + added > maxSize) {
                    if (!hasContent && sb.length() > 0) {
                        // 重叠前缀 + 当前单元超出上限：放弃本次重叠，保证单元完整入片
                        sb.setLength(0);
                        continue;
                    }
                    break;
                }
                if (needJoiner) {
                    sb.append(join);
                }
                sb.append(unit);
                hasContent = true;
                index++;
            }
            if (index == start) {
                // 兜底：单个单元超长时按长度硬切
                String unit = cleaned.get(index);
                List<String> hard = hardSplit(unit, maxSize);
                chunks.addAll(hard);
                index++;
                prevTail = overlap > 0 ? tail(hard.get(hard.size() - 1), overlap) : "";
                continue;
            }
            String chunk = sb.toString().strip();
            if (!chunk.isEmpty()) {
                chunks.add(chunk);
            }
            prevTail = overlap > 0 ? tail(chunk, overlap) : "";
        }
        return chunks;
    }

    private static String tail(String s, int n) {
        if (s == null || s.isEmpty() || n <= 0) {
            return "";
        }
        return s.length() <= n ? s : s.substring(s.length() - n);
    }

    // ---------------------------------------------------------------------
    // 策略 4：段落语义
    // ---------------------------------------------------------------------

    private List<String> splitParagraph(String text, int size, int overlap) {
        List<String> paragraphs = new ArrayList<>();
        for (String p : text.split("\\n\\s*\\n")) {
            if (!p.isBlank()) {
                paragraphs.add(p.strip());
            }
        }
        if (paragraphs.size() <= 1) {
            // 没有空行分段时退化为按单换行分段
            paragraphs = new ArrayList<>();
            for (String p : text.split("\\n")) {
                if (!p.isBlank()) {
                    paragraphs.add(p.strip());
                }
            }
        }
        if (paragraphs.isEmpty()) {
            return List.of();
        }
        List<String> chunks = new ArrayList<>();
        List<String> buffer = new ArrayList<>();
        for (String p : paragraphs) {
            if (p.length() <= size) {
                buffer.add(p);
            } else {
                if (!buffer.isEmpty()) {
                    chunks.addAll(mergeUnits(buffer, size, overlap, "\n\n"));
                    buffer.clear();
                }
                chunks.addAll(splitRecursive(p, size, overlap));
            }
        }
        if (!buffer.isEmpty()) {
            chunks.addAll(mergeUnits(buffer, size, overlap, "\n\n"));
        }
        return chunks;
    }

    // ---------------------------------------------------------------------
    // 策略 5：句级合并
    // ---------------------------------------------------------------------

    private List<String> splitSentence(String text, int size, int overlap) {
        List<String> rawUnits = new ArrayList<>();
        Matcher matcher = SENTENCE_BOUNDARY.matcher(text);
        int start = 0;
        while (matcher.find()) {
            int end = matcher.end();
            if (end > start) {
                rawUnits.add(text.substring(start, end));
            }
            start = end;
        }
        if (start < text.length()) {
            rawUnits.add(text.substring(start));
        }
        List<String> units = new ArrayList<>();
        for (String unit : rawUnits) {
            if (unit.isBlank()) {
                continue;
            }
            if (unit.length() <= size) {
                units.add(unit);
            } else {
                units.addAll(splitToUnits(unit, 0, size));
            }
        }
        return mergeUnits(units, size, overlap, "");
    }

    // ---------------------------------------------------------------------
    // 策略 6：标题结构
    // ---------------------------------------------------------------------

    private List<String> splitHeading(String text, int size, int overlap) {
        List<String> sections = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String line : text.split("\n", -1)) {
            if (isHeadingLine(line)) {
                String existing = current.toString().strip();
                if (!existing.isEmpty()) {
                    sections.add(existing);
                }
                current.setLength(0);
            }
            if (current.length() > 0) {
                current.append('\n');
            }
            current.append(line.stripTrailing());
        }
        String tailSection = current.toString().strip();
        if (!tailSection.isEmpty()) {
            sections.add(tailSection);
        }
        if (sections.isEmpty()) {
            return List.of();
        }

        // 只有标题没有正文的段落并入下一段，避免产生只有标题的碎片
        List<String> merged = new ArrayList<>();
        for (int i = 0; i < sections.size(); i++) {
            String section = sections.get(i);
            if (isHeadingOnly(section) && i + 1 < sections.size()) {
                merged.add(section + "\n" + sections.get(i + 1));
                i++;
            } else {
                merged.add(section);
            }
        }

        List<String> chunks = new ArrayList<>();
        for (String section : merged) {
            if (section.length() <= size) {
                chunks.add(section);
            } else {
                chunks.addAll(splitRecursive(section, size, overlap));
            }
        }
        return chunks;
    }

    private static boolean isHeadingLine(String line) {
        String trimmed = line.strip();
        if (trimmed.isEmpty()) {
            return false;
        }
        if (MARKDOWN_HEADING.matcher(trimmed).matches()) {
            return true;
        }
        return trimmed.length() <= 80 && CHAPTER_HEADING.matcher(trimmed).matches();
    }

    private static boolean isHeadingOnly(String section) {
        String[] lines = section.split("\n");
        boolean hasHeading = false;
        for (String line : lines) {
            if (line.isBlank()) {
                continue;
            }
            if (!isHeadingLine(line)) {
                return false;
            }
            hasHeading = true;
        }
        return hasHeading;
    }
}

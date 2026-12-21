package com.henry.rag.chunking;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 标题 / 章节路径提取：为每个分片生成「文档标题 + 章节路径」前缀，写入索引文本，
 * 提升依赖标题词（章名、节名、文档主题）才能命中的召回效果。
 *
 * <p>识别的标题结构（从保守到常见）：</p>
 * <ol>
 *   <li>Markdown 标题：{@code # 一级} ~ {@code ###### 六级}（级别 = # 个数）；</li>
 *   <li>中文章节标题：行首的「第X章 / 篇 / 部」（一级）与「第X节」（二级）；</li>
 *   <li>中文序号标题：行首或句末标点之后独占一行的「一、xxx」（二级）；</li>
 *   <li>括号序号标题：同样位置独占一行的「（一）xxx」（三级）。</li>
 * </ol>
 *
 * <p>「第X条」「1.」等条款 / 枚举编号不作为章节标题，避免把每条制度都当成章节，
 * 让章节路径退化成对正文的复述。</p>
 */
public final class HeadingPathExtractor {

    /** 文档标题 / 章节路径前缀的最大长度 */
    static final int MAX_TITLE_CHARS = 40;
    static final int MAX_SECTION_PATH_CHARS = 120;
    static final int MAX_PREFIX_CHARS = 180;

    /** Markdown 标题 */
    private static final Pattern MARKDOWN = Pattern.compile("(?m)^(#{1,6})[ \\t]+(.+?)[ \\t]*#*[ \\t]*$");
    /** 中文章节标题（第X章/篇/部/节） */
    private static final Pattern CHAPTER = Pattern.compile(
            "(?m)^[ \\t]*(第[零〇一二三四五六七八九十百千万两\\d]{1,6}[章篇部节][^\\n]{0,38})[ \\t]*$");
    /** 中文序号标题：一、xxx（独占一行或紧跟冒号） */
    private static final Pattern CN_NUMBERED = Pattern.compile(
            "(?m)(?:^|(?<=[。！？；\\n]))[ \\t]*([一二三四五六七八九十]{1,3}、[^\\n。！？；：]{1,26})(?=[ \\t]*(?:\\n|$|：))");
    /** 括号序号标题：（一）xxx（独占一行或紧跟冒号） */
    private static final Pattern BRACKET_NUMBERED = Pattern.compile(
            "(?m)(?:^|(?<=[。！？；\\n]))[ \\t]*(（[一二三四五六七八九十]{1,3}）[^\\n。！？；：]{1,26})(?=[ \\t]*(?:\\n|$|：))");

    private HeadingPathExtractor() {
    }

    /** 标题定位：在文档文本中的起始下标、层级与标题文本 */
    public record Heading(int offset, int level, String title) {
    }

    /**
     * 扫描文档中的全部标题（按出现位置排序）。
     */
    public static List<Heading> scan(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<Heading> headings = new ArrayList<>();
        Matcher md = MARKDOWN.matcher(text);
        while (md.find()) {
            String title = cleanTitle(md.group(2));
            if (!title.isEmpty()) {
                // 以标题行起点作为位置，保证正文首片（起点与标题行起点对齐）也能带上章节路径
                headings.add(new Heading(md.start(), md.group(1).length(), title));
            }
        }
        Matcher chapter = CHAPTER.matcher(text);
        while (chapter.find()) {
            String raw = chapter.group(1);
            String title = cleanTitle(raw);
            if (!title.isEmpty()) {
                int level = raw.contains("节") ? 2 : 1;
                headings.add(new Heading(chapter.start(1), level, title));
            }
        }
        Matcher cn = CN_NUMBERED.matcher(text);
        while (cn.find()) {
            String title = cleanTitle(cn.group(1));
            if (!title.isEmpty()) {
                headings.add(new Heading(cn.start(1), 2, title));
            }
        }
        Matcher bracket = BRACKET_NUMBERED.matcher(text);
        while (bracket.find()) {
            String title = cleanTitle(bracket.group(1));
            if (!title.isEmpty()) {
                headings.add(new Heading(bracket.start(1), 3, title));
            }
        }
        headings.sort(Comparator.comparingInt(Heading::offset).thenComparingInt(Heading::level));
        return headings;
    }

    /**
     * 计算某个字符位置所处的章节路径（层级栈按「同级替换、低级替换高级」合并），
     * 无标题时返回空串。
     */
    public static String pathAt(List<Heading> headings, int offset) {
        if (headings == null || headings.isEmpty()) {
            return "";
        }
        Deque<Heading> stack = new ArrayDeque<>();
        for (Heading heading : headings) {
            if (heading.offset() > offset) {
                break;
            }
            while (!stack.isEmpty() && stack.peek().level() >= heading.level()) {
                stack.pop();
            }
            stack.push(heading);
        }
        if (stack.isEmpty()) {
            return "";
        }
        List<String> titles = new ArrayList<>(stack.size());
        Iterator<Heading> it = stack.descendingIterator();
        while (it.hasNext()) {
            titles.add(it.next().title());
        }
        String path = String.join(" > ", titles);
        return path.length() <= MAX_SECTION_PATH_CHARS ? path : path.substring(0, MAX_SECTION_PATH_CHARS);
    }

    /**
     * 文档标题：优先取原文件名（去掉扩展名），为空时退回正文首个短行。
     */
    public static String documentTitle(String sourceName, String text) {
        String name = stripExtension(sourceName);
        if (!name.isEmpty()) {
            return name.length() <= MAX_TITLE_CHARS ? name : name.substring(0, MAX_TITLE_CHARS);
        }
        if (text != null) {
            for (String line : text.split("\n")) {
                String trimmed = line.strip();
                if (trimmed.isEmpty()) {
                    continue;
                }
                if (trimmed.length() <= MAX_TITLE_CHARS && !trimmed.matches(".*[。！？；].*")) {
                    return trimmed;
                }
                break;
            }
        }
        return "";
    }

    /**
     * 构造写入索引文本的前缀：{@code 【文档：xxx｜章节：A > B】\n}；
     * 两者都为空时返回空串。
     */
    public static String prefix(String docTitle, String sectionPath) {
        boolean hasTitle = docTitle != null && !docTitle.isBlank();
        boolean hasSection = sectionPath != null && !sectionPath.isBlank();
        if (!hasTitle && !hasSection) {
            return "";
        }
        StringBuilder sb = new StringBuilder("【");
        if (hasTitle) {
            sb.append("文档：").append(docTitle.strip());
        }
        if (hasSection) {
            if (hasTitle) {
                sb.append("｜");
            }
            sb.append("章节：").append(sectionPath.strip());
        }
        sb.append("】\n");
        String prefix = sb.toString();
        return prefix.length() <= MAX_PREFIX_CHARS ? prefix : prefix.substring(0, MAX_PREFIX_CHARS);
    }

    private static String cleanTitle(String raw) {
        if (raw == null) {
            return "";
        }
        String title = raw.replaceAll("\\s+", " ").strip();
        return title.length() <= 60 ? title : title.substring(0, 60);
    }

    private static String stripExtension(String name) {
        if (name == null || name.isBlank()) {
            return "";
        }
        String n = name.strip();
        int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
        if (slash >= 0 && slash < n.length() - 1) {
            n = n.substring(slash + 1);
        }
        int dot = n.lastIndexOf('.');
        if (dot > 0) {
            n = n.substring(0, dot);
        }
        return n.strip();
    }
}

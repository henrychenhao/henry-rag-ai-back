package com.henry.rag.rag;

/**
 * 行内引用 [n] 的程序化校验器（支持流式 token）。
 *
 * <p>提示词约束只能降低模型引用越界编号的概率，无法完全避免（例如本轮只有 3 个可引用片段，
 * 模型仍可能写出 [5]）。这里在输出侧再次校验：只保留 1..maxIndex 范围内的引用编号，
 * 越界编号直接剔除，避免前端出现无法定位的假引用。</p>
 *
 * <p>流式场景下 {@code [n]} 可能被拆到相邻 token（如 "["、"5"、"]"），
 * 因此遇到末尾可能是未完成引用的片段时先暂存，待后续 token 到齐或流结束时再判定。</p>
 */
public final class CitationStreamSanitizer {

    private final int maxIndex;
    private final StringBuilder pending = new StringBuilder();

    public CitationStreamSanitizer(int maxIndex) {
        this.maxIndex = maxIndex;
    }

    /**
     * 接收一个流式 token，返回当前可以安全输出的文本（可能为空串）。
     */
    public String accept(String token) {
        if (token == null || token.isEmpty()) {
            return "";
        }
        pending.append(token);
        String text = pending.toString();
        // 末尾形如 "[", "[1", "[12", "[1]", "[12]" 时，可能是被切断的引用，先暂存
        int holdFrom = findHoldStart(text);
        if (holdFrom < 0) {
            pending.setLength(0);
            return sanitize(text, maxIndex);
        }
        String ready = text.substring(0, holdFrom);
        pending.setLength(0);
        pending.append(text.substring(holdFrom));
        return sanitize(ready, maxIndex);
    }

    /**
     * 流结束时输出剩余暂存内容。
     */
    public String flush() {
        if (pending.length() == 0) {
            return "";
        }
        String text = pending.toString();
        pending.setLength(0);
        return sanitize(text, maxIndex);
    }

    /**
     * 返回末尾未完成引用的起始下标；没有则返回 -1。
     */
    private static int findHoldStart(String text) {
        int len = text.length();
        // 最多回看 4 个字符："[" + 两位数字 + "]"
        for (int back = 1; back <= 4 && back <= len; back++) {
            String tail = text.substring(len - back);
            if (tail.matches("\\[\\d{0,2}\\]?")) {
                return len - back;
            }
        }
        return -1;
    }

    /**
     * 校验完整文本中的 [n]：范围内的保留，越界的剔除；不改动 Markdown 链接 [text](url)。
     */
    public static String sanitize(String text, int maxIndex) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(text.length());
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("\\[(\\d{1,2})\\](?!\\()")
                .matcher(text);
        int last = 0;
        while (matcher.find()) {
            int n = Integer.parseInt(matcher.group(1));
            sb.append(text, last, matcher.start());
            if (maxIndex > 0 && n >= 1 && n <= maxIndex) {
                sb.append(matcher.group());
            }
            last = matcher.end();
        }
        sb.append(text, last, text.length());
        return sb.toString();
    }
}

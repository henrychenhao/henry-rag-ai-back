package com.henry.rag.transformer;

import org.springframework.ai.document.Document;
import org.springframework.ai.document.DocumentTransformer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 名单/花名册类文档的"班级标题感知"改写器，解决切分后学生与班级标题分离的问题。
 *
 * <p>背景：花名册按"班级标题 + 学生名单"顺序排列，通用 TokenTextSplitter 按长度切分后，
 * 同一班级的学生会被切到不同片段，且片段内可能只剩下一个"不属于自己"的相邻班级标题，
 * 导致检索命中也无法正确归属（例：一（6）班的学生紧跟一（7）班标题，AI 会答错班级）。</p>
 *
 * <p>策略：入库前将每个班级标题之后的数据行统一改写为「[一（N）班] 原行内容」，
 * 使每行自描述归属。此后无论怎么切分、检索到哪个片段，学生行与其班级永远同行，
 * 归属判定从"靠运气召回标题片段"变为"确定性携带"。</p>
 *
 * <p>兼容性：未命中标题行的普通文档（无"一（N）班"式标题）原样返回，零副作用；
 * 标题行之前的内容（文档前言等）不强行归属，同样原样保留。</p>
 */
public class ClassSectionTransformer implements DocumentTransformer {

    /** 匹配"一（6）班"这类班级标题行，兼容全角/半角括号 */
    private static final Pattern SECTION_HEADER_PATTERN =
            Pattern.compile("^\\s*[一二三四五六七八九十百千\\d]+[（(]\\d+[）)]班\\s*$");

    @Override
    public List<Document> apply(List<Document> documents) {
        List<Document> result = new ArrayList<>(documents.size());
        for (Document document : documents) {
            result.add(rewrite(document));
        }
        return result;
    }

    /**
     * 单文档改写：命中标题行后，后续非空数据行统一追加班级前缀；
     * 未命中任何标题行则原样返回（普通文档不受影响）。
     */
    private Document rewrite(Document document) {
        String text = document.getText();
        if (text == null || text.isBlank()) {
            return document;
        }

        String[] lines = text.split("\\R");
        String currentSection = null;
        boolean headerFound = false;
        StringBuilder rewritten = new StringBuilder(text.length() + 256);
        for (String line : lines) {
            String trimmed = line.strip();
            if (SECTION_HEADER_PATTERN.matcher(trimmed).matches()) {
                currentSection = trimmed;
                headerFound = true;
                rewritten.append(line).append('\n');
            } else if (currentSection != null && !trimmed.isEmpty()) {
                rewritten.append('[').append(currentSection).append("] ").append(line).append('\n');
            } else {
                rewritten.append(line).append('\n');
            }
        }

        if (!headerFound) {
            return document;
        }
        Map<String, Object> metadata = document.getMetadata();
        return new Document(rewritten.toString(), metadata);
    }
}

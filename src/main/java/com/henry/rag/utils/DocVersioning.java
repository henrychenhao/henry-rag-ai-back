package com.henry.rag.utils;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 资料版本标识工具：把原文件名规范化为逻辑文档标识（doc_key），并计算文件内容指纹。
 *
 * <p>doc_key 相同的上传视为同一份资料的新版本，而不是一份新资料。
 * 规范化仅做「不影响文档身份」的清洗：去掉路径前缀、全角/多余空白、零宽字符，统一小写。</p>
 */
public final class DocVersioning {

    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_ARCHIVED = "ARCHIVED";
    /** 已删除（回收站）：不再参与检索与列表默认展示，保留原文件、向量与历史引用，可恢复或彻底删除 */
    public static final String STATUS_DELETED = "DELETED";

    private static final Pattern ZERO_WIDTH = Pattern.compile("[\\u200B-\\u200D\\u2060\\uFEFF]");
    private static final Pattern WHITESPACE_RUN = Pattern.compile("[\\s\\u00A0\\u3000]+");

    private DocVersioning() {
    }

    /**
     * 由原文件名生成逻辑文档标识；空文件名返回 null。
     *
     * <p>示例："  企业办公室 规章制度.DOC " 与 "企业办公室\u3000规章制度.doc" 归一后都是
     * "企业办公室 规章制度.doc"。</p>
     */
    public static String docKey(String fileName) {
        if (fileName == null) {
            return null;
        }
        String name = fileName;
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = Normalizer.normalize(name, Normalizer.Form.NFKC);
        name = ZERO_WIDTH.matcher(name).replaceAll("");
        name = WHITESPACE_RUN.matcher(name.trim()).replaceAll(" ");
        name = name.toLowerCase(Locale.ROOT);
        return name.isEmpty() ? null : name;
    }

    /**
     * 文件内容 SHA-256（小写十六进制），用于判断同名文件内容是否真的变化。
     */
    public static String sha256(byte[] bytes) {
        if (bytes == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 文本内容 SHA-256，便于测试与无需字节数组的场景（按 UTF-8 编码）。
     */
    public static String sha256(String text) {
        return text == null ? null : sha256(text.getBytes(StandardCharsets.UTF_8));
    }
}

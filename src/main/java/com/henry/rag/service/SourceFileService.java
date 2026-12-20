package com.henry.rag.service;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.pojo.vo.SourceLocateVO;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.SourceLocator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.tika.Tika;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 原文件服务：读取 OSS 中的原始文件，提供内嵌预览、下载以及分片在原文中的定位。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SourceFileService {

    /** 文本类原文超过该长度时只返回定位片段附近的窗口，避免超大文件拖垮前端 */
    private static final int MAX_FULL_TEXT_CHARS = 400_000;
    /** 超长文本窗口在定位片段两侧保留的上下文字符数 */
    private static final int WINDOW_PADDING = 15_000;

    private static final Set<String> IMAGE_EXTS = Set.of("png", "jpg", "jpeg", "gif", "bmp", "webp", "svg");
    private static final Set<String> PLAIN_TEXT_EXTS = Set.of(
            "txt", "md", "markdown", "csv", "tsv", "json", "xml", "log", "html", "htm", "yml", "yaml", "sql");

    private final AliOssFileMapper aliOssFileMapper;
    private final AliOssUtil aliOssUtil;

    /**
     * 按 ID 查询知识库文件，不存在时抛出 IllegalArgumentException。
     */
    public AliOssFile requireFile(Long fileId) {
        if (fileId == null) {
            throw new IllegalArgumentException("缺少文件 ID");
        }
        AliOssFile file = aliOssFileMapper.selectById(fileId);
        if (file == null) {
            throw new IllegalArgumentException("未找到对应的知识库文件");
        }
        return file;
    }

    /**
     * 读取原始文件字节。
     */
    public byte[] loadBytes(AliOssFile file) {
        return aliOssUtil.downloadBytes(file.getUrl());
    }

    /**
     * 取文件名后缀（小写，不含点）。
     */
    public String extOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        int idx = fileName.lastIndexOf('.');
        if (idx < 0 || idx == fileName.length() - 1) {
            return "";
        }
        return fileName.substring(idx + 1).toLowerCase(Locale.ROOT);
    }

    /**
     * 按后缀推断响应 Content-Type。
     */
    public MediaType mediaTypeOf(String fileName) {
        String ext = extOf(fileName);
        return switch (ext) {
            case "pdf" -> MediaType.APPLICATION_PDF;
            case "png" -> MediaType.IMAGE_PNG;
            case "jpg", "jpeg" -> MediaType.IMAGE_JPEG;
            case "gif" -> MediaType.IMAGE_GIF;
            case "webp" -> MediaType.parseMediaType("image/webp");
            case "svg" -> MediaType.parseMediaType("image/svg+xml");
            case "bmp" -> MediaType.parseMediaType("image/bmp");
            case "txt", "md", "markdown", "log" -> new MediaType("text", "plain", StandardCharsets.UTF_8);
            case "csv", "tsv" -> new MediaType("text", "csv", StandardCharsets.UTF_8);
            case "html", "htm" -> new MediaType("text", "html", StandardCharsets.UTF_8);
            case "json" -> MediaType.APPLICATION_JSON;
            case "xml" -> MediaType.APPLICATION_XML;
            case "doc" -> MediaType.parseMediaType("application/msword");
            case "docx" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.wordprocessingml.document");
            case "xls" -> MediaType.parseMediaType("application/vnd.ms-excel");
            case "xlsx" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
            case "ppt" -> MediaType.parseMediaType("application/vnd.ms-powerpoint");
            case "pptx" -> MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.presentationml.presentation");
            default -> MediaType.APPLICATION_OCTET_STREAM;
        };
    }

    /**
     * 在原文件中定位分片所在位置：
     * <ul>
     *   <li>PDF：逐页抽取文本匹配，返回所在页码与总页数；</li>
     *   <li>图片：直接预览；</li>
     *   <li>其他可解析格式：Tika 抽取全文后匹配，返回原文与高亮区间；</li>
     *   <li>无法解析：返回 other，仅支持打开/下载原文件。</li>
     * </ul>
     *
     * @param fileId 文件 ID
     * @param needle 分片文本（可为空，表示仅打开原文件不做定位）
     */
    public SourceLocateVO locate(Long fileId, String needle) {
        AliOssFile file = requireFile(fileId);
        String fileName = file.getFileName() == null ? "未命名文件" : file.getFileName();
        String ext = extOf(fileName);
        byte[] bytes = loadBytes(file);

        if ("pdf".equals(ext)) {
            return locateInPdf(file, fileName, bytes, needle);
        }
        if (IMAGE_EXTS.contains(ext)) {
            return SourceLocateVO.builder()
                    .fileId(fileId)
                    .fileName(fileName)
                    .ext(ext)
                    .fileType("image")
                    .previewable(true)
                    .located(false)
                    .build();
        }
        return locateInText(file, fileName, ext, bytes, needle);
    }

    private SourceLocateVO locateInPdf(AliOssFile file, String fileName, byte[] bytes, String needle) {
        Long fileId = Long.valueOf(file.getId());
        try (PDDocument document = Loader.loadPDF(bytes)) {
            int totalPages = document.getNumberOfPages();
            Integer page = null;
            boolean hasNeedle = needle != null && !needle.isBlank();
            if (hasNeedle && totalPages > 0) {
                PDFTextStripper stripper = new PDFTextStripper();
                List<String> pageTexts = new ArrayList<>(totalPages);
                for (int p = 1; p <= totalPages; p++) {
                    stripper.setStartPage(p);
                    stripper.setEndPage(p);
                    pageTexts.add(stripper.getText(document));
                }
                int locatedPage = SourceLocator.locatePage(pageTexts, needle);
                if (locatedPage < 0 && totalPages > 1) {
                    // 跨页片段兜底：拼接相邻两页再匹配
                    for (int i = 0; i < totalPages - 1; i++) {
                        if (SourceLocator.contains(pageTexts.get(i) + "\n" + pageTexts.get(i + 1), needle)) {
                            locatedPage = i + 1;
                            break;
                        }
                    }
                }
                if (locatedPage > 0) {
                    page = locatedPage;
                }
            }
            String message = null;
            if (hasNeedle && page == null) {
                message = "未能在原文中精确定位该片段，已打开原文件";
            }
            return SourceLocateVO.builder()
                    .fileId(fileId)
                    .fileName(fileName)
                    .ext("pdf")
                    .fileType("pdf")
                    .previewable(true)
                    .located(page != null)
                    .page(page)
                    .totalPages(totalPages)
                    .message(message)
                    .build();
        } catch (IOException e) {
            log.warn("PDF 解析失败: fileId={}, fileName={}, err={}", fileId, fileName, e.getMessage());
            return SourceLocateVO.builder()
                    .fileId(fileId)
                    .fileName(fileName)
                    .ext("pdf")
                    .fileType("pdf")
                    .previewable(true)
                    .located(false)
                    .message("PDF 文本解析失败，已直接打开原文件")
                    .build();
        }
    }

    private SourceLocateVO locateInText(AliOssFile file, String fileName, String ext, byte[] bytes, String needle) {
        Long fileId = Long.valueOf(file.getId());
        String text = null;
        try {
            text = new Tika().parseToString(new ByteArrayInputStream(bytes));
        } catch (Exception e) {
            log.warn("原文件文本抽取失败: fileId={}, fileName={}, err={}", fileId, fileName, e.getMessage());
        }
        if ((text == null || text.isBlank()) && PLAIN_TEXT_EXTS.contains(ext)) {
            text = new String(bytes, StandardCharsets.UTF_8);
        }
        boolean textAvailable = text != null && !text.isBlank();
        if (!textAvailable) {
            return SourceLocateVO.builder()
                    .fileId(fileId)
                    .fileName(fileName)
                    .ext(ext)
                    .fileType("other")
                    .previewable(false)
                    .located(false)
                    .message("该文件格式暂不支持在线预览原文，请直接打开或下载原文件")
                    .build();
        }

        SourceLocator.Span span = (needle == null || needle.isBlank()) ? null : SourceLocator.locate(text, needle);
        int totalChars = text.length();
        int start = span == null ? -1 : span.start();
        int end = span == null ? -1 : span.end();
        boolean truncated = false;
        String returned = text;
        int localStart = start;
        int localEnd = end;

        if (text.length() > MAX_FULL_TEXT_CHARS) {
            int center = start >= 0 ? start : 0;
            int from = Math.max(0, center - WINDOW_PADDING);
            from = Math.min(from, Math.max(0, text.length() - 1));
            int to = Math.min(text.length(), (start >= 0 ? end : from) + WINDOW_PADDING);
            returned = text.substring(from, to);
            localStart = start >= 0 ? Math.max(0, start - from) : -1;
            localEnd = end >= 0 ? Math.min(returned.length(), Math.max(0, end - from)) : -1;
            truncated = true;
        }

        String message = null;
        if (needle != null && !needle.isBlank() && span == null) {
            message = truncated
                    ? "未能在原文中精确定位该片段，已展示原文开头部分"
                    : "未能在原文中精确定位该片段，已展示原文全部内容";
        } else if (truncated) {
            message = "原文较长，已截取片段附近的内容展示";
        }

        return SourceLocateVO.builder()
                .fileId(fileId)
                .fileName(fileName)
                .ext(ext)
                .fileType("text")
                .previewable(true)
                .located(span != null)
                .start(localStart >= 0 ? localStart : null)
                .end(localEnd >= 0 ? localEnd : null)
                .totalChars(totalChars)
                .text(returned)
                .truncated(truncated)
                .message(message)
                .build();
    }
}

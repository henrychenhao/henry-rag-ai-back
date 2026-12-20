package com.henry.rag.service;

import com.henry.rag.entity.AliOssFile;
import com.henry.rag.pojo.vo.VersionDiffVO;
import com.henry.rag.utils.VersionDiffUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.tika.Tika;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;

/**
 * 资料版本对比：抽取两个版本的正文文本，做行级 diff 并返回上下文片段。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VersionDiffService {

    private static final Set<String> PLAIN_TEXT_EXTS = Set.of(
            "txt", "md", "markdown", "csv", "tsv", "json", "xml", "log", "html", "htm", "yml", "yaml", "sql");

    private final SourceFileService sourceFileService;

    public VersionDiffVO diff(Long fromId, Long toId) {
        if (fromId == null || toId == null) {
            throw new IllegalArgumentException("请选择要对比的两个版本");
        }
        if (fromId.equals(toId)) {
            throw new IllegalArgumentException("请选择两个不同的版本进行对比");
        }
        AliOssFile from = sourceFileService.requireFile(fromId);
        AliOssFile to = sourceFileService.requireFile(toId);

        String fromText = extractText(from);
        String toText = extractText(to);
        if ((fromText == null || fromText.isBlank()) && (toText == null || toText.isBlank())) {
            throw new IllegalArgumentException("未能从两个版本中抽取到可比对的文本（可能为扫描件或图片），请下载原文件查看");
        }

        VersionDiffUtil.DiffResult result = VersionDiffUtil.diff(fromText, toText);
        String message;
        if (result.isIdentical()) {
            message = "两个版本的正文内容一致";
        } else if (result.isTruncated()) {
            message = "内容较长，仅对比了前 " + VersionDiffUtil.MAX_LINES + " 行非空文本";
        } else {
            message = null;
        }
        return VersionDiffVO.builder()
                .fromId(fromId)
                .toId(toId)
                .fromFileName(from.getFileName())
                .toFileName(to.getFileName())
                .fromVersion(from.getVersion())
                .toVersion(to.getVersion())
                .fromChunkCount(from.getChunkCount())
                .toChunkCount(to.getChunkCount())
                .added(result.getAdded())
                .removed(result.getRemoved())
                .unchanged(result.getUnchanged())
                .identical(result.isIdentical())
                .truncated(result.isTruncated())
                .lines(result.getLines())
                .message(message)
                .build();
    }

    /**
     * 抽取文件正文：PDF 用 PDFBox 按页抽取，其余用 Tika；纯文本类抽取为空时按 UTF-8 兜底。
     */
    private String extractText(AliOssFile file) {
        byte[] bytes = sourceFileService.loadBytes(file);
        String fileName = file.getFileName() == null ? "" : file.getFileName();
        String ext = sourceFileService.extOf(fileName);
        try {
            if ("pdf".equals(ext)) {
                try (PDDocument document = Loader.loadPDF(bytes)) {
                    return new PDFTextStripper().getText(document);
                }
            }
            String text = new Tika().parseToString(new ByteArrayInputStream(bytes));
            if (text != null && !text.isBlank()) {
                return text;
            }
        } catch (Exception e) {
            log.warn("版本对比文本抽取失败: fileId={}, fileName={}, err={}", file.getId(), fileName, e.getMessage());
        }
        if (PLAIN_TEXT_EXTS.contains(ext)) {
            try {
                return new String(bytes, StandardCharsets.UTF_8);
            } catch (Exception ignored) {
                return "";
            }
        }
        throw new IllegalArgumentException("文件「" + fileName + "」暂不支持版本对比，请下载两个版本自行比对");
    }
}

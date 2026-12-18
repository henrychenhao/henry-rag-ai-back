package com.henry.rag.controller;

/**
 * @Title: KnowledgeController
 * @Author Henry
 * @Package com.Henry.rag.controller
 * @Date 2025/2/8 20:35
 * @description: 知识库
 */

import com.alibaba.fastjson2.JSON;
import com.henry.rag.chunking.ChunkingOptions;
import com.henry.rag.chunking.ChunkingService;
import com.henry.rag.chunking.ChunkingStrategy;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.pojo.dto.QueryFileDTO;
import com.henry.rag.pojo.vo.ChunkItemVO;
import com.henry.rag.pojo.vo.ChunkPreviewVO;
import com.henry.rag.service.AliOssFileService;
import com.henry.rag.utils.AliOssUtil;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Tag(name = "KnowledgeController", description = "知识库管理接口")
@Slf4j
@RestController
@RequestMapping(ApplicationConstant.API_VERSION + "/knowledge")
public class KnowledgeController {

    /** 预览接口最多返回的分片条数，避免超大文档拖慢前端渲染 */
    private static final int MAX_PREVIEW_CHUNKS = 100;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private AliOssUtil aliOssUtil;

    @Autowired
    private ChunkingService chunkingService;

    @Autowired
    private AliOssFileService aliOssFileService;

    /**
     * 上传附件接口
     *
     * <p>支持按使用人选择的分片策略（strategy/chunkSize/chunkOverlap）切分后向量化入库；
     * 未传分片参数时保持历史默认行为（TokenTextSplitter 默认参数）。</p>
     *
     * @param files 上传文件
     * @param chunkOptions 分片参数（表单字段自动绑定，可缺省）
     * @return 上传结果
     */
    @Operation(summary = "upload", description = "上传附件并按所选分片策略向量化入库")
    @PostMapping(value = "file/upload", headers = "content-type=multipart/form-data")
    public BaseResponse upload(@RequestParam("file") List<MultipartFile> files,
                               @ModelAttribute ChunkingOptions chunkOptions) {
        if (files == null || files.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请上传文件");
        }
        ChunkingOptions options = chunkOptions == null ? new ChunkingOptions() : chunkOptions;
        try {
            options.validate();
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
        ChunkingStrategy strategy = options.strategyEnum();

        // 上传文件
        for (MultipartFile file : files) {
            // 上传OSS
            try {
                if (file.isEmpty()) {
                    return ResultUtils.error(ErrorCode.PARAMS_ERROR, "上传文件为空");
                }
                // 原文件名
                String originalFilename = file.getOriginalFilename();
                // 文件后缀
                String extension = originalFilename == null ? "" : originalFilename.substring(originalFilename.lastIndexOf("."));
                // 随机文件名（OSS)
                String objectName = UUID.randomUUID() + extension;
                String url = aliOssUtil.upload(file.getBytes(), objectName);

                // 向量化
                // 1. 读取文件 txt pdf docx doc（Tika 解析）
                TikaDocumentReader reader = new TikaDocumentReader(file.getResource());
                List<Document> documents = reader.read();

                // 2. 按所选策略切分（内部已包含花名册班级标题感知改写）
                List<Document> splitDocuments = chunkingService.split(documents, options);
                if (splitDocuments.isEmpty()) {
                    return ResultUtils.error(ErrorCode.PARAMS_ERROR, "文件未解析到有效文本：" + originalFilename);
                }

                // 3. 向量化并保存向量 自动调用向量模型向量化方法
                vectorStore.add(splitDocuments);

                // 持久化到数据库（记录分片策略与分片数，便于列表展示与后续追溯）
                long currMillis = System.currentTimeMillis();
                aliOssFileService.save(AliOssFile.builder()
                        .fileName(originalFilename)
                        .vectorId(JSON.toJSONString(splitDocuments.stream().map(Document::getId).collect(Collectors.toList())))
                        .url(url)
                        .chunkStrategy(strategy.name())
                        .chunkCount(splitDocuments.size())
                        .createTime(new Date(currMillis))
                        .updateTime(new Date(currMillis))
                        .build());

            } catch (IOException e) {
                log.error("上传文件失败", e);
                return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "上传文件失败");
            } catch (Exception e) {
                log.error("上传文件失败", e);
                return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "向量化失败：" + e.getMessage());
            }
        }
        return ResultUtils.success("文件上传成功");
    }

    /**
     * 分片效果预览：只解析和切分，不调用 embedding、不写向量库/数据库。
     * 支持上传文件（file 表单字段）或直接传文本（text 表单字段）。
     */
    @Operation(summary = "chunkPreview", description = "实时预览分片效果（不向量化、不入库）")
    @PostMapping(value = "/chunk/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public BaseResponse<ChunkPreviewVO> previewChunks(@RequestParam(value = "file", required = false) MultipartFile file,
                                                      @RequestParam(value = "text", required = false) String text,
                                                      @ModelAttribute ChunkingOptions chunkOptions) {
        ChunkingOptions options = chunkOptions == null ? new ChunkingOptions() : chunkOptions;
        try {
            options.validate();
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }

        List<Document> documents;
        if (file != null && !file.isEmpty()) {
            try {
                documents = new TikaDocumentReader(file.getResource()).read();
            } catch (Exception e) {
                log.warn("预览文档解析失败: {}", file.getOriginalFilename(), e);
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, "文档解析失败，请确认文件格式是否受支持");
            }
        } else if (text != null && !text.isBlank()) {
            documents = new ArrayList<>();
            documents.add(new Document(text));
        } else {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择要预览的文件");
        }

        long begin = System.currentTimeMillis();
        List<Document> chunks = chunkingService.split(documents, options);
        long elapsed = System.currentTimeMillis() - begin;
        if (chunks.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "未解析到有效文本，暂不支持纯图片/扫描版文件");
        }

        int totalChars = documents.stream()
                .map(Document::getText)
                .filter(t -> t != null)
                .mapToInt(t -> t.strip().length())
                .sum();

        int chunkCount = chunks.size();
        int minChars = Integer.MAX_VALUE;
        int maxChars = 0;
        long sumChars = 0;
        List<ChunkItemVO> items = new ArrayList<>(Math.min(chunkCount, MAX_PREVIEW_CHUNKS));
        for (int i = 0; i < chunkCount; i++) {
            String content = chunks.get(i).getText();
            int len = content == null ? 0 : content.length();
            minChars = Math.min(minChars, len);
            maxChars = Math.max(maxChars, len);
            sumChars += len;
            if (i < MAX_PREVIEW_CHUNKS) {
                items.add(ChunkItemVO.builder()
                        .index(i)
                        .content(content)
                        .charCount(len)
                        .build());
            }
        }
        int avgChars = (int) Math.round((double) sumChars / chunkCount);
        ChunkingStrategy strategy = options.strategyEnum();

        ChunkPreviewVO vo = ChunkPreviewVO.builder()
                .strategy(strategy.name())
                .strategyLabel(strategy.getLabel())
                .strategyDescription(strategy.getDescription())
                .chunkSize(options.sizeValue())
                .chunkOverlap(options.overlapValue())
                .sizeUnit(strategy.getSizeUnit())
                .totalChars(totalChars)
                .chunkCount(chunkCount)
                .returnedCount(items.size())
                .truncated(chunkCount > items.size())
                .avgChars(avgChars)
                .minChars(minChars == Integer.MAX_VALUE ? 0 : minChars)
                .maxChars(maxChars)
                .elapsedMs(elapsed)
                .chunks(items)
                .build();
        return ResultUtils.success(vo);
    }

    @Operation(summary = "contents", description = "文件查询")
    @GetMapping("/contents")
    public BaseResponse queryFiles(QueryFileDTO request) {
        if (request.getPage() == null || request.getPageSize() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "page 或 pageSize为空");
        }
        return aliOssFileService.queryPage(request);
    }

    @Operation(summary = "delete", description = "文件删除")
    @DeleteMapping("/delete")
    public BaseResponse deleteFiles(@RequestParam("ids") List<Long> ids) {
        return aliOssFileService.deleteFiles(ids);
    }


    @Operation(summary = "download", description = "文件下载")
    @GetMapping("/download")
    public BaseResponse downloadFiles(@RequestParam("ids") List<Long> ids) {
        return aliOssFileService.downloadFiles(ids);
    }
}

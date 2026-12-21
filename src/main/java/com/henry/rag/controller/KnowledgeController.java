package com.henry.rag.controller;

/**
 * @Title: KnowledgeController
 * @Author Henry
 * @Package com.Henry.rag.controller
 * @Date 2025/2/8 20:35
 * @description: 知识库
 */

import com.alibaba.fastjson2.JSON;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AuditService;
import com.henry.rag.chunking.ChunkRecommender;
import com.henry.rag.chunking.ChunkingOptions;
import com.henry.rag.chunking.ChunkingService;
import com.henry.rag.chunking.ChunkingStrategy;
import com.henry.rag.common.ApplicationConstant;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.context.BaseContext;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.LifecycleNotice;
import com.henry.rag.pojo.dto.FileMetaUpdateRequest;
import com.henry.rag.pojo.dto.LifecycleActionRequest;
import com.henry.rag.pojo.dto.QueryFileDTO;
import com.henry.rag.pojo.vo.ChunkItemVO;
import com.henry.rag.pojo.vo.ChunkPreviewVO;
import com.henry.rag.pojo.vo.ChunkRecommendationVO;
import com.henry.rag.pojo.vo.LifecycleScanVO;
import com.henry.rag.pojo.vo.VersionDiffVO;
import com.henry.rag.rag.HybridRetriever;
import com.henry.rag.rag.QueryRouter;
import com.henry.rag.service.AliOssFileService;
import com.henry.rag.service.KbLifecycleService;
import com.henry.rag.service.VersionDiffService;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.structured.StructuredTableMeta;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import com.henry.rag.utils.LifecycleDates;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private ChunkRecommender chunkRecommender;

    @Autowired
    private AliOssFileService aliOssFileService;

    @Autowired
    private StructuredDataService structuredDataService;

    @Autowired
    private KbLifecycleService kbLifecycleService;

    @Autowired
    private VersionDiffService versionDiffService;

    @Autowired
    private HybridRetriever hybridRetriever;

    @Autowired
    private AccessControlService accessControlService;

    @Autowired
    private AuditService auditService;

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
    @Operation(summary = "upload", description = "上传附件并按所选分片策略向量化入库；同名资料再次上传会生成新版本并下线旧版本")
    @PostMapping(value = "file/upload", headers = "content-type=multipart/form-data")
    public BaseResponse upload(@RequestParam("file") List<MultipartFile> files,
                               @ModelAttribute ChunkingOptions chunkOptions) {
        if (files == null || files.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请上传文件");
        }
        ChunkingOptions baseOptions = chunkOptions == null ? new ChunkingOptions() : chunkOptions;
        if (!baseOptions.isAuto()) {
            try {
                baseOptions.validate();
            } catch (IllegalArgumentException e) {
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
            }
        }

        List<String> results = new ArrayList<>();
        for (MultipartFile file : files) {
            if (file == null || file.isEmpty()) {
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, "上传文件为空");
            }
            try {
                results.add(ingestFile(file, baseOptions));
            } catch (IllegalArgumentException e) {
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
            } catch (IOException e) {
                log.error("上传文件失败", e);
                return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "上传文件失败");
            } catch (Exception e) {
                log.error("上传文件失败", e);
                return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "向量化失败：" + e.getMessage());
            }
        }
        return ResultUtils.success(results.size() == 1 ? results.get(0) : String.join("；", results));
    }

    /**
     * 单个文件入库（含同 doc_key 版本替换）。
     *
     * <p>顺序为「先写新、再切旧」：解析/切分失败不影响旧版本；新版本 OSS、向量、结构化表全部就绪后，
     * 才把旧版本置为 SUPERSEDED 并清理旧向量与旧结构化表，旧版本 OSS 文件保留供历史引用追溯。</p>
     */
    private String ingestFile(MultipartFile file, ChunkingOptions baseOptions) throws IOException {
        String originalFilename = file.getOriginalFilename();
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new IllegalArgumentException("文件名不能为空");
        }
        String extension = originalFilename.contains(".")
                ? originalFilename.substring(originalFilename.lastIndexOf(".")) : "";
        byte[] fileBytes = file.getBytes();
        String contentHash = DocVersioning.sha256(fileBytes);
        String docKey = DocVersioning.docKey(originalFilename);
        if (docKey == null) {
            throw new IllegalArgumentException("文件名不能为空");
        }

        // 同一逻辑文档的最新版本（不限状态，已下线/已过期资料再次上传也作为新版本处理）；升级前的历史数据按规范化文件名匹配
        AliOssFile latest = aliOssFileService.findLatestByDocKey(docKey);
        if (latest != null && accessControlService != null) {
            // 换版需要对该资料有管理权限（管理员 / 上传人 / 角色授予 MANAGE）
            accessControlService.requireManage(latest);
        }
        int latestVersion = latest == null || latest.getVersion() == null ? 0 : latest.getVersion();
        if (latest != null && DocLifecyclePolicy.isActive(latest)
                && contentHash != null && contentHash.equalsIgnoreCase(latest.getContentHash())) {
            return "文件内容未变化，已跳过「" + originalFilename + "」（当前 v" + latestVersion + "）";
        }

        // 1. 读取文件 txt pdf docx doc（Tika 解析），source 元数据保持为原文件名
        List<Document> documents;
        try {
            documents = new TikaDocumentReader(new NamedByteArrayResource(fileBytes, originalFilename)).read();
        } catch (Exception e) {
            log.warn("文档解析失败: {}", originalFilename, e);
            throw new IllegalArgumentException("文档解析失败：" + originalFilename);
        }

        // 2. strategy=AUTO 时按文档内容智能推荐最优策略与参数
        ChunkingOptions options = baseOptions;
        if (baseOptions.isAuto()) {
            ChunkRecommendationVO recommendation = chunkRecommender.recommend(documents);
            if (recommendation == null) {
                throw new IllegalArgumentException("文件未解析到有效文本：" + originalFilename);
            }
            options = new ChunkingOptions();
            options.setStrategy(recommendation.getStrategy());
            options.setChunkSize(recommendation.getChunkSize());
            options.setChunkOverlap(recommendation.getChunkOverlap());
        }

        // 3. 按所选策略切分（内部已包含花名册班级标题感知改写）
        List<Document> splitDocuments = chunkingService.split(documents, options);
        if (splitDocuments.isEmpty()) {
            throw new IllegalArgumentException("文件未解析到有效文本：" + originalFilename);
        }

        // 4. 上传 OSS：新版本使用新对象，旧版本 OSS 对象保留
        String objectName = UUID.randomUUID() + extension;
        String url = aliOssUtil.upload(fileBytes, objectName);

        int version = latestVersion + 1;
        long now = System.currentTimeMillis();
        AliOssFile fileRecord = AliOssFile.builder()
                .fileName(originalFilename)
                .docKey(docKey)
                .version(version)
                .docStatus(DocVersioning.STATUS_ACTIVE)
                .prevVersionId(latest == null ? null : latest.getId())
                .contentHash(contentHash)
                .effectiveFrom(new Date(now))
                .owner(latest == null ? null : latest.getOwner())
                .uploaderId(resolveUploaderId(latest))
                .reviewCycleDays(latest == null ? null : latest.getReviewCycleDays())
                .url(url)
                .chunkStrategy(options.strategyEnum().name())
                .chunkCount(splitDocuments.size())
                .createTime(new Date(now))
                .updateTime(new Date(now))
                .build();

        List<Document> enriched = new ArrayList<>(splitDocuments.size());
        try {
            // 5. 先落库拿到新版本文件 ID，向量 metadata 携带 fileId / docKey / version 以支持范围隔离与后续过期过滤
            aliOssFileService.save(fileRecord);
            String fileId = String.valueOf(fileRecord.getId());
            for (Document doc : splitDocuments) {
                Map<String, Object> metadata = doc.getMetadata() == null
                        ? new HashMap<>() : new HashMap<>(doc.getMetadata());
                metadata.put("fileName", originalFilename);
                metadata.put("fileId", fileId);
                metadata.put("docKey", docKey);
                metadata.put("version", version);
                metadata.put("docStatus", DocVersioning.STATUS_ACTIVE);
                enriched.add(new Document(doc.getId(), doc.getText(), metadata));
            }

            // 6. 新版本向量化并保存（此时旧版本仍在服务）
            vectorStore.add(enriched);
            hybridRetriever.onChunksAdded(enriched);
            fileRecord.setVectorId(JSON.toJSONString(enriched.stream().map(Document::getId).collect(Collectors.toList())));
            fileRecord.setUpdateTime(new Date());
            aliOssFileService.updateById(fileRecord);

            // 7. 抽取结构化表（新版本生成 kb_data_{newFileId}，旧表在切换时清理）
            String rawText = documents.stream()
                    .map(Document::getText)
                    .filter(t -> t != null && !t.isBlank())
                    .collect(Collectors.joining("\n"));
            structuredDataService.extractAndStore(Long.valueOf(fileRecord.getId()), originalFilename, rawText);
        } catch (RuntimeException e) {
            cleanupFailedIngest(fileRecord, enriched, url);
            throw e;
        }

        if (auditService != null) {
            auditService.allow(BaseContext.getCurrentId(), latest == null ? "FILE_UPLOAD" : "FILE_VERSION",
                    "DOC", docKey, "上传「" + originalFilename + "」v" + version + "（chunks=" + splitDocuments.size() + "）");
        }
        // 8. 新版本就绪后切换：旧版本下线（SUPERSEDED），清理旧向量与旧结构化表
        if (latest != null) {
            supersedeOldVersion(latest);
            return "文件上传成功：「" + originalFilename + "」已更新为 v" + version + "，旧版本 v" + latestVersion + " 已下线";
        }
        return "文件上传成功";
    }

    /**
     * 资料所有者：换版沿用原上传人（管理员代传不会夺走归属），首次上传为当前用户。
     */
    private Long resolveUploaderId(AliOssFile latest) {
        if (latest != null && latest.getUploaderId() != null) {
            return latest.getUploaderId();
        }
        return BaseContext.getCurrentId();
    }

    private List<AliOssFile> requireManageFiles(List<Long> ids, String action) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<AliOssFile> files = aliOssFileService.listByIds(ids);
        if (files != null) {
            for (AliOssFile file : files) {
                if (accessControlService != null) {
                    accessControlService.requireManage(file);
                }
                if (auditService != null) {
                    auditService.allow(BaseContext.getCurrentId(), action, "DOC",
                            AccessControlService.docKeyOf(file), "操作资料「" + file.getFileName() + "」");
                }
            }
        }
        return files == null ? List.of() : files;
    }

    private void requireViewModelFiles(Long fromId, Long toId) {
        if (accessControlService == null) {
            return;
        }
        Long userId = BaseContext.getCurrentId();
        for (Long id : List.of(fromId, toId)) {
            AliOssFile file = id == null ? null : aliOssFileService.getById(id);
            if (file != null) {
                accessControlService.requireView(userId, file);
            }
        }
    }

    /**
     * 新版本入库中途失败时清理本次产生的残留（向量、结构化表、记录、OSS），旧版本不受影响。
     */
    private void cleanupFailedIngest(AliOssFile fileRecord, List<Document> enriched, String url) {
        if (!enriched.isEmpty()) {
            try {
                List<String> ids = enriched.stream().map(Document::getId).collect(Collectors.toList());
                vectorStore.delete(ids);
                hybridRetriever.onChunksRemoved(ids);
            } catch (Exception e) {
                log.warn("清理失败版本向量失败（fileId={}）: {}", fileRecord.getId(), e.getMessage());
            }
        }
        if (fileRecord.getId() != null) {
            try {
                structuredDataService.deleteByFileId(Long.valueOf(fileRecord.getId()));
            } catch (Exception e) {
                log.warn("清理失败版本结构化表失败（fileId={}）: {}", fileRecord.getId(), e.getMessage());
            }
            try {
                aliOssFileService.removeById(fileRecord.getId());
            } catch (Exception e) {
                log.warn("清理失败版本记录失败（fileId={}）: {}", fileRecord.getId(), e.getMessage());
            }
        }
        if (url != null) {
            try {
                aliOssUtil.deleteOss(url);
            } catch (Exception e) {
                log.warn("清理失败版本 OSS 文件失败（{}）: {}", url, e.getMessage());
            }
        }
    }

    /**
     * 旧版本下线：先改状态为 SUPERSEDED，再删除旧向量与旧结构化表；旧版本 OSS 与数据库记录保留，历史引用仍可打开。
     */
    private void supersedeOldVersion(AliOssFile previous) {
        try {
            previous.setDocStatus(DocVersioning.STATUS_SUPERSEDED);
            previous.setUpdateTime(new Date());
            aliOssFileService.updateById(previous);
        } catch (Exception e) {
            log.error("旧版本 {} 状态更新为 SUPERSEDED 失败", previous.getId(), e);
        }
        if (previous.getId() != null) {
            try {
                kbLifecycleService.closeNoticesForFile(previous.getId().longValue(), DocLifecyclePolicy.ACTION_SUPERSEDED);
            } catch (Exception e) {
                log.warn("关闭旧版本 {} 待处理提醒失败: {}", previous.getId(), e.getMessage());
            }
        }
        try {
            List<String> oldVectorIds = previous.getVectorId() == null || previous.getVectorId().isBlank()
                    ? List.of() : JSON.parseArray(previous.getVectorId(), String.class);
            if (oldVectorIds != null && !oldVectorIds.isEmpty()) {
                vectorStore.delete(oldVectorIds);
                hybridRetriever.onChunksRemoved(oldVectorIds);
            }
        } catch (Exception e) {
            log.error("清理旧版本 {} 向量失败（旧分片可能仍可被召回）: {}", previous.getId(), e.getMessage());
        }
        try {
            structuredDataService.deleteByFileId(Long.valueOf(previous.getId()));
        } catch (Exception e) {
            log.warn("清理旧版本 {} 结构化表失败: {}", previous.getId(), e.getMessage());
        }
    }

    /**
     * 保留原文件名的字节资源：TikaDocumentReader 会把 resource.getFilename() 写入向量 metadata.source。
     */
    private static final class NamedByteArrayResource extends ByteArrayResource {
        private final String filename;

        private NamedByteArrayResource(byte[] byteArray, String filename) {
            super(byteArray);
            this.filename = filename;
        }

        @Override
        public String getFilename() {
            return filename;
        }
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
        ChunkingOptions requested = chunkOptions == null ? new ChunkingOptions() : chunkOptions;
        boolean auto = requested.isAuto();
        if (!auto) {
            try {
                requested.validate();
            } catch (IllegalArgumentException e) {
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
            }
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

        // strategy=AUTO：先评估全部策略，按推荐结果确定实际策略与参数
        ChunkRecommendationVO recommendation = null;
        ChunkingOptions options = requested;
        if (auto) {
            recommendation = chunkRecommender.recommend(documents);
            if (recommendation == null) {
                return ResultUtils.error(ErrorCode.PARAMS_ERROR, "未解析到有效文本，暂不支持纯图片/扫描版文件");
            }
            options = new ChunkingOptions();
            options.setStrategy(recommendation.getStrategy());
            options.setChunkSize(recommendation.getChunkSize());
            options.setChunkOverlap(recommendation.getChunkOverlap());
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
                .auto(auto)
                .recommendation(recommendation)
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

    @Operation(summary = "delete", description = "文件删除（软删：移入回收站，保留原文件与历史引用，可恢复）")
    @DeleteMapping("/delete")
    public BaseResponse deleteFiles(@RequestParam("ids") List<Long> ids) {
        requireManageFiles(ids, "FILE_DELETE");
        return aliOssFileService.deleteFiles(ids);
    }

    @Operation(summary = "restore", description = "从回收站恢复资料（仅最新版本可恢复，恢复后重新参与检索）")
    @PostMapping("/restore")
    public BaseResponse restoreFiles(@RequestParam("ids") List<Long> ids) {
        requireManageFiles(ids, "FILE_RESTORE");
        return aliOssFileService.restoreFiles(ids);
    }

    @Operation(summary = "purge", description = "彻底删除回收站中的资料（清理向量、原文件、结构化表与提醒，不可恢复）")
    @DeleteMapping("/purge")
    public BaseResponse purgeFiles(@RequestParam("ids") List<Long> ids) {
        requireManageFiles(ids, "FILE_PURGE");
        return aliOssFileService.purgeFiles(ids);
    }

    @Operation(summary = "fileVersions", description = "查询同一资料的全部版本（按版本号倒序）")
    @GetMapping("/file/versions")
    public BaseResponse<List<AliOssFile>> listFileVersions(@RequestParam("id") Long id) {
        if (accessControlService != null && id != null) {
            AliOssFile target = aliOssFileService.getById(id);
            if (target != null) {
                accessControlService.requireView(BaseContext.getCurrentId(), target);
            }
        }
        try {
            return ResultUtils.success(aliOssFileService.listVersions(id));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "fileDiff", description = "对比同一资料两个版本的正文差异（行级 diff）")
    @GetMapping("/file/diff")
    public BaseResponse<VersionDiffVO> diffFileVersions(@RequestParam("fromId") Long fromId,
                                                        @RequestParam("toId") Long toId) {
        requireViewModelFiles(fromId, toId);
        try {
            return ResultUtils.success(versionDiffService.diff(fromId, toId));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        } catch (IllegalStateException e) {
            return ResultUtils.error(ErrorCode.SYSTEM_ERROR, e.getMessage());
        } catch (Exception e) {
            log.error("资料版本对比失败: fromId={}, toId={}", fromId, toId, e);
            return ResultUtils.error(ErrorCode.SYSTEM_ERROR, "版本对比失败：" + e.getMessage());
        }
    }

    @Operation(summary = "updateFileMeta", description = "编辑资料属性：负责人、复核周期、生效/失效时间")
    @PostMapping("/file/meta")
    public BaseResponse updateFileMeta(@RequestBody FileMetaUpdateRequest request) {
        if (request == null || request.getId() == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "缺少文件 ID");
        }
        requireManageFiles(List.of(request.getId()), "FILE_META_UPDATE");
        try {
            return ResultUtils.success(kbLifecycleService.updateMeta(request));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }


    @Operation(summary = "download", description = "文件下载")
    @GetMapping("/download")
    public BaseResponse downloadFiles(@RequestParam("ids") List<Long> ids) {
        List<AliOssFile> files = aliOssFileService.listByIds(ids);
        if (files != null && accessControlService != null) {
            Long userId = BaseContext.getCurrentId();
            for (AliOssFile file : files) {
                accessControlService.requireView(userId, file);
                if (auditService != null) {
                    auditService.allow(userId, "FILE_DOWNLOAD", "DOC", AccessControlService.docKeyOf(file),
                            "下载资料「" + file.getFileName() + "」");
                }
            }
        }
        return aliOssFileService.downloadFiles(ids);
    }

    @Operation(summary = "rebuildStructured", description = "为已上传的历史文档重建结构化表（从向量分片还原文本并抽取）")
    @com.henry.rag.annotation.AdminOnly
    @PostMapping("/structured/rebuild")
    public BaseResponse<Map<String, Object>> rebuildStructuredData() {
        return ResultUtils.success(structuredDataService.rebuildAll());
    }

    @Operation(summary = "listStructured", description = "查看已登记的结构化表")
    @GetMapping("/structured/list")
    public BaseResponse<List<StructuredTableMeta>> listStructuredData() {
        List<StructuredTableMeta> tables = structuredDataService.listTables(List.of());
        if (accessControlService != null) {
            var scope = accessControlService.resolve(BaseContext.getCurrentId());
            if (!scope.admin()) {
                tables = QueryRouter.filterTables(tables, scope.docKeys());
            }
        }
        return ResultUtils.success(tables);
    }

    // ==================== 资料生命周期：续期 / 下线 / 到期提醒 ====================

    @Operation(summary = "renewFiles", description = "资料续期：设置新的失效时间并恢复生效，同时关闭待处理提醒")
    @PostMapping("/lifecycle/renew")
    public BaseResponse renewFiles(@RequestBody LifecycleActionRequest request) {
        if (request == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请求参数不能为空");
        }
        requireManageFiles(request.getIds(), "FILE_RENEW");
        try {
            Date effectiveTo = LifecycleDates.parseDue(request.getEffectiveTo());
            String message = kbLifecycleService.renew(request.getIds(), effectiveTo,
                    request.getReviewCycleDays(), request.getOwner());
            return ResultUtils.success(message);
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "offlineFiles", description = "资料下线：立即停止参与检索（保留向量与原件，可续期恢复）")
    @PostMapping("/lifecycle/offline")
    public BaseResponse offlineFiles(@RequestBody LifecycleActionRequest request) {
        if (request == null) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请求参数不能为空");
        }
        requireManageFiles(request.getIds(), "FILE_OFFLINE");
        try {
            return ResultUtils.success(kbLifecycleService.offline(request.getIds()));
        } catch (IllegalArgumentException e) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, e.getMessage());
        }
    }

    @Operation(summary = "listLifecycleNotices", description = "查询资料生命周期提醒，status 默认 PENDING，可传 ALL / DONE / CLOSED；非管理员仅返回授权范围内资料的提醒")
    @GetMapping("/lifecycle/notices")
    public BaseResponse<List<LifecycleNotice>> listLifecycleNotices(@RequestParam(required = false) String status) {
        List<LifecycleNotice> notices = kbLifecycleService.listNotices(status);
        var scope = accessControlService.resolve(BaseContext.getCurrentId());
        if (!scope.admin()) {
            Set<String> allowed = scope.docKeys();
            notices = notices.stream()
                    .filter(n -> n.getFileName() != null
                            && (allowed.contains(n.getFileName()) || allowed.contains(DocVersioning.docKey(n.getFileName()))))
                    .toList();
        }
        return ResultUtils.success(notices);
    }

    @Operation(summary = "scanLifecycle", description = "手动触发资料生命周期扫描（自动过期 + 临期提醒），与每日定时任务逻辑一致")
    @PostMapping("/lifecycle/scan")
    @com.henry.rag.annotation.AdminOnly
    public BaseResponse<LifecycleScanVO> scanLifecycle() {
        return ResultUtils.success(kbLifecycleService.scan());
    }

}

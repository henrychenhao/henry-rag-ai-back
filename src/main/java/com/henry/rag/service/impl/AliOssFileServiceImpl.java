package com.henry.rag.service.impl;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.henry.rag.access.AccessControlService;
import com.henry.rag.access.AccessScope;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.context.BaseContext;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.pojo.dto.QueryFileDTO;
import com.henry.rag.service.AliOssFileService;
import com.henry.rag.service.KbLifecycleService;
import com.henry.rag.mapper.AliOssFileMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.rag.HybridRetriever;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Objects;

/**
* @author Henry
* @description 针对表【ali_oss_file】的数据库操作Service实现
* @createDate 2025-02-08 20:51:33
*/
@Slf4j
@Service
public class AliOssFileServiceImpl extends ServiceImpl<AliOssFileMapper, AliOssFile>
    implements AliOssFileService{

    @Autowired
    private AliOssFileMapper aliOssFileMapper;

    @Autowired
    private VectorStore vectorStore;

    @Autowired
    private AliOssUtil aliOssUtil;

    @Autowired
    private StructuredDataService structuredDataService;

    @Autowired
    private KbLifecycleService kbLifecycleService;

    @Autowired
    private HybridRetriever hybridRetriever;

    @Autowired
    private AccessControlService accessControlService;

    @Override
    public AliOssFile findLatestByDocKey(String docKey) {
        if (docKey == null || docKey.isBlank()) {
            return null;
        }
        try {
            List<AliOssFile> versions = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                    .eq(AliOssFile::getDocKey, docKey)
                    .orderByDesc(AliOssFile::getVersion)
                    .orderByDesc(AliOssFile::getId));
            if (versions != null && !versions.isEmpty()) {
                return versions.get(0);
            }
            // 兼容升级前的历史数据：doc_key 为空时按规范化文件名匹配，并把 doc_key / version 回填
            List<AliOssFile> legacy = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                    .isNull(AliOssFile::getDocKey)
                    .orderByDesc(AliOssFile::getId));
            if (legacy != null) {
                AliOssFile matched = null;
                for (AliOssFile file : legacy) {
                    if (!docKey.equals(DocVersioning.docKey(file.getFileName()))) {
                        continue;
                    }
                    if (matched == null || isNewer(file, matched)) {
                        matched = file;
                    }
                }
                if (matched != null) {
                    if (matched.getVersion() == null) {
                        matched.setVersion(1);
                    }
                    matched.setDocKey(docKey);
                    matched.setUpdateTime(new java.util.Date());
                    aliOssFileMapper.updateById(matched);
                    return matched;
                }
            }
        } catch (Exception e) {
            log.warn("查询资料最新版本失败（docKey={}）: {}", docKey, e.getMessage());
        }
        return null;
    }

    private static boolean isNewer(AliOssFile candidate, AliOssFile current) {
        int cv = candidate.getVersion() == null ? 1 : candidate.getVersion();
        int ov = current.getVersion() == null ? 1 : current.getVersion();
        if (cv != ov) {
            return cv > ov;
        }
        int ci = candidate.getId() == null ? Integer.MIN_VALUE : candidate.getId();
        int oi = current.getId() == null ? Integer.MIN_VALUE : current.getId();
        return ci > oi;
    }

    /**
     * 查询文件
     * @param request
     * @return
     */
    @Override
    public BaseResponse queryPage(QueryFileDTO request) {
        Page<AliOssFile> page = new Page<>(request.getPage(), request.getPageSize());
        // 访问控制：普通用户只能看到授权范围内的资料（含其历史版本）；管理员不限制
        List<String> allowedDocKeys = null;
        if (accessControlService != null) {
            AccessScope scope = accessControlService.resolve(BaseContext.getCurrentId());
            if (!scope.admin()) {
                allowedDocKeys = new ArrayList<>(scope.docKeys());
            }
        }
        IPage<AliOssFile> fileList = aliOssFileMapper.findByFileNameContaining(page, request.getFileName(),
                request.getDocStatus() == null || request.getDocStatus().isBlank() ? null : request.getDocStatus().trim().toUpperCase(),
                allowedDocKeys);
        return ResultUtils.success(fileList);
    }

    /**
     * 软删除：移入回收站（状态 DELETED）。不清理向量 / OSS / 结构化表，历史引用与恢复能力都保留；
     * 检索链路已按状态过滤（{@link DocLifecyclePolicy#isActive}），因此删除后不会再被召回。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public BaseResponse deleteFiles(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择文件");
        }
        List<AliOssFile> aliOssFiles = aliOssFileMapper.selectByIds(ids);
        if (aliOssFiles == null || aliOssFiles.isEmpty()) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "文件不存在或已删除");
        }
        Date now = new Date();
        int count = 0;
        for (AliOssFile file : aliOssFiles) {
            if (DocVersioning.STATUS_DELETED.equalsIgnoreCase(file.getDocStatus())) {
                continue;
            }
            file.setDocStatus(DocVersioning.STATUS_DELETED);
            file.setUpdateTime(now);
            aliOssFileMapper.updateById(file);
            closeNoticesQuietly(file, DocLifecyclePolicy.ACTION_DELETED);
            count++;
        }
        if (count == 0) {
            return ResultUtils.error(ErrorCode.OPERATION_ERROR, "所选文件已在回收站中");
        }
        return ResultUtils.success("已将 " + count + " 个文件移入回收站（原文件与历史引用保留，可随时恢复）");
    }

    /**
     * 从回收站恢复：仅允许恢复该逻辑文档的最新版本（避免旧版本与当前版本同时生效）；
     * 原有效期已过则重置为长期有效，恢复后重新参与检索。
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public BaseResponse restoreFiles(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择文件");
        }
        List<AliOssFile> aliOssFiles = aliOssFileMapper.selectByIds(ids);
        if (aliOssFiles == null || aliOssFiles.isEmpty()) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "文件不存在");
        }
        Date now = new Date();
        int restored = 0;
        int skipped = 0;
        int resetExpiry = 0;
        for (AliOssFile file : aliOssFiles) {
            if (!DocVersioning.STATUS_DELETED.equalsIgnoreCase(file.getDocStatus())) {
                skipped++;
                continue;
            }
            AliOssFile latest = file.getDocKey() == null || file.getDocKey().isBlank()
                    ? null : findLatestByDocKey(file.getDocKey());
            if (latest != null && latest.getId() != null && !Objects.equals(latest.getId(), file.getId())) {
                // 历史版本恢复会与当前生效版本同时参与检索，需先恢复最新版本
                skipped++;
                continue;
            }
            file.setDocStatus(DocVersioning.STATUS_ACTIVE);
            if (file.getEffectiveTo() != null && !file.getEffectiveTo().after(now)) {
                file.setEffectiveTo(null);
                resetExpiry++;
            }
            file.setUpdateTime(now);
            aliOssFileMapper.updateById(file);
            restored++;
        }
        if (restored == 0) {
            return ResultUtils.error(ErrorCode.OPERATION_ERROR,
                    "没有可恢复的资料（仅回收站中的最新版本可恢复，历史版本请恢复最新版本或重新上传）");
        }
        StringBuilder message = new StringBuilder("已恢复 ").append(restored).append(" 份资料");
        if (resetExpiry > 0) {
            message.append("，其中 ").append(resetExpiry).append(" 份原有效期已过，已重置为长期有效");
        }
        if (skipped > 0) {
            message.append("；跳过 ").append(skipped).append(" 份（不在回收站或为历史版本）");
        }
        return ResultUtils.success(message.toString());
    }

    /**
     * 彻底删除：仅允许删除回收站中的资料，清理向量、OSS 原文件、结构化表、提醒与数据库记录。
     * 物理清理失败只记录告警，不阻塞其余步骤与整批操作。
     */
    @Override
    public BaseResponse purgeFiles(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择文件");
        }
        List<AliOssFile> aliOssFiles = aliOssFileMapper.selectByIds(ids);
        if (aliOssFiles == null || aliOssFiles.isEmpty()) {
            return ResultUtils.error(ErrorCode.NOT_FOUND_ERROR, "文件不存在");
        }
        int purged = 0;
        int skipped = 0;
        for (AliOssFile file : aliOssFiles) {
            if (!DocVersioning.STATUS_DELETED.equalsIgnoreCase(file.getDocStatus())) {
                skipped++;
                continue;
            }
            Long fileId = file.getId() == null ? null : file.getId().longValue();
            try {
                List<String> vectorIds = file.getVectorId() == null || file.getVectorId().isBlank()
                        ? List.of() : JSON.parseArray(file.getVectorId(), String.class);
                if (vectorIds != null && !vectorIds.isEmpty()) {
                    vectorStore.delete(vectorIds);
                    hybridRetriever.onChunksRemoved(vectorIds);
                }
            } catch (Exception e) {
                log.warn("彻底删除资料 {} 向量失败（可能残留分片）: {}", file.getId(), e.getMessage());
            }
            try {
                if (file.getUrl() != null && !file.getUrl().isBlank()) {
                    aliOssUtil.deleteOss(file.getUrl());
                }
            } catch (Exception e) {
                log.warn("彻底删除资料 {} OSS 原文件失败: {}", file.getId(), e.getMessage());
            }
            if (fileId != null) {
                try {
                    structuredDataService.deleteByFileId(fileId);
                } catch (Exception e) {
                    log.warn("彻底删除资料 {} 结构化表失败: {}", file.getId(), e.getMessage());
                }
                try {
                    kbLifecycleService.deleteNoticesForFile(fileId);
                } catch (Exception e) {
                    log.warn("彻底删除资料 {} 生命周期提醒失败: {}", file.getId(), e.getMessage());
                }
            }
            aliOssFileMapper.deleteById(file.getId());
            purged++;
        }
        if (purged == 0) {
            return ResultUtils.error(ErrorCode.OPERATION_ERROR, "只能彻底删除回收站中的资料");
        }
        StringBuilder message = new StringBuilder("已彻底删除 ").append(purged).append(" 份资料");
        if (skipped > 0) {
            message.append("；跳过 ").append(skipped).append(" 份（不在回收站）");
        }
        return ResultUtils.success(message.toString());
    }

    @Override
    public List<AliOssFile> listVersions(Long fileId) {
        if (fileId == null) {
            throw new IllegalArgumentException("缺少文件 ID");
        }
        AliOssFile file = aliOssFileMapper.selectById(fileId);
        if (file == null) {
            throw new IllegalArgumentException("未找到对应的知识库文件");
        }
        String docKey = file.getDocKey() != null && !file.getDocKey().isBlank()
                ? file.getDocKey() : DocVersioning.docKey(file.getFileName());
        if (docKey == null) {
            return new ArrayList<>(List.of(file));
        }
        List<AliOssFile> versions = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                .eq(AliOssFile::getDocKey, docKey)
                .orderByDesc(AliOssFile::getVersion)
                .orderByDesc(AliOssFile::getId));
        List<AliOssFile> result = versions == null ? new ArrayList<>() : new ArrayList<>(versions);
        boolean containsSelf = result.stream().anyMatch(v -> Objects.equals(v.getId(), file.getId()));
        if (!containsSelf) {
            // 兼容历史数据：当前文件 doc_key 尚未回填时也一并返回
            result.add(file);
            result.sort(Comparator
                    .comparing((AliOssFile f) -> f.getVersion() == null ? 1 : f.getVersion())
                    .thenComparing(f -> f.getId() == null ? Integer.MIN_VALUE : f.getId())
                    .reversed());
        }
        return result;
    }

    private void closeNoticesQuietly(AliOssFile file, String action) {
        if (file.getId() == null) {
            return;
        }
        try {
            kbLifecycleService.closeNoticesForFile(file.getId().longValue(), action);
        } catch (Exception e) {
            log.warn("关闭资料 {} 待处理提醒失败: {}", file.getId(), e.getMessage());
        }
    }

    @Override
    public BaseResponse downloadFiles(List<Long> ids) {
        List<AliOssFile> aliOssFiles = aliOssFileMapper.selectByIds(ids);
        if (ids.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择文件");
        }
        for (AliOssFile aliOssFile : aliOssFiles){
            String url = aliOssFile.getUrl();
            String fileName = extractFileName(url);
            aliOssUtil.download(fileName);
        }
        return ResultUtils.success("下载成功");
    }
    public static String extractFileName(String url) {
        // 找到最后一个斜杠的位置
        int lastSlashIndex = url.lastIndexOf('/');
        if (lastSlashIndex == -1) {
            return url; // 如果没有找到斜杠，返回整个URL
        }
        // 从最后一个斜杠之后的部分截取
        return url.substring(lastSlashIndex + 1);
    }

}





package com.henry.rag.service.impl;

import com.alibaba.fastjson2.JSON;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.henry.rag.common.BaseResponse;
import com.henry.rag.common.ErrorCode;
import com.henry.rag.common.ResultUtils;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.pojo.dto.QueryFileDTO;
import com.henry.rag.service.AliOssFileService;
import com.henry.rag.mapper.AliOssFileMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.structured.StructuredDataService;
import com.henry.rag.utils.AliOssUtil;
import com.henry.rag.utils.DocVersioning;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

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

    @Override
    public AliOssFile findActiveByDocKey(String docKey) {
        if (docKey == null || docKey.isBlank()) {
            return null;
        }
        try {
            AliOssFile current = aliOssFileMapper.selectOne(new LambdaQueryWrapper<AliOssFile>()
                    .eq(AliOssFile::getDocKey, docKey)
                    .eq(AliOssFile::getDocStatus, DocVersioning.STATUS_ACTIVE)
                    .orderByDesc(AliOssFile::getVersion)
                    .last("LIMIT 1"));
            if (current != null) {
                return current;
            }
            // 兼容升级前的历史数据：doc_key 为空时按规范化文件名匹配，并把 doc_key / version 回填
            List<AliOssFile> legacy = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                    .isNull(AliOssFile::getDocKey)
                    .eq(AliOssFile::getDocStatus, DocVersioning.STATUS_ACTIVE));
            if (legacy != null) {
                for (AliOssFile file : legacy) {
                    if (docKey.equals(DocVersioning.docKey(file.getFileName()))) {
                        if (file.getVersion() == null) {
                            file.setVersion(1);
                        }
                        file.setDocKey(docKey);
                        file.setUpdateTime(new java.util.Date());
                        aliOssFileMapper.updateById(file);
                        return file;
                    }
                }
            }
        } catch (Exception e) {
            log.warn("查询资料生效版本失败（docKey={}）: {}", docKey, e.getMessage());
        }
        return null;
    }


    /**
     * 查询文件
     * @param request
     * @return
     */
    @Override
    public BaseResponse queryPage(QueryFileDTO request) {
        Page<AliOssFile> page = new Page<>(request.getPage(), request.getPageSize());
        IPage<AliOssFile> fileList = aliOssFileMapper.findByFileNameContaining(page, request.getFileName());
        return ResultUtils.success(fileList);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public BaseResponse deleteFiles(List<Long> ids) {
        List<AliOssFile> aliOssFiles = aliOssFileMapper.selectByIds(ids);
        if (ids.isEmpty()) {
            return ResultUtils.error(ErrorCode.PARAMS_ERROR, "请选择文件");
        }
        int count = aliOssFileMapper.deleteBatchIds(ids);
        if (count == 0) {
            return ResultUtils.error(ErrorCode.OPERATION_ERROR, "删除失败");
        }
        for (AliOssFile aliOssFile : aliOssFiles) {
            List<String> vectorIds = JSON.parseArray(aliOssFile.getVectorId(), String.class);
            vectorStore.delete(vectorIds);
            aliOssUtil.deleteOss(aliOssFile.getUrl());
            structuredDataService.deleteByFileId(Long.valueOf(aliOssFile.getId()));
        }

        return ResultUtils.success("成功删除"+ count + "个文件");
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





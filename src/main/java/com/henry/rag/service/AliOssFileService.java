package com.henry.rag.service;

import com.henry.rag.common.BaseResponse;
import com.henry.rag.entity.AliOssFile;
import com.baomidou.mybatisplus.extension.service.IService;
import com.henry.rag.pojo.dto.QueryFileDTO;

import java.util.List;

/**
* @author Henry
* @description 针对表【ali_oss_file】的数据库操作Service
* @createDate 2025-02-08 20:51:33
*/
public interface AliOssFileService extends IService<AliOssFile> {

    BaseResponse queryPage(QueryFileDTO request);

    BaseResponse deleteFiles(List<Long> ids);

    BaseResponse downloadFiles(List<Long> ids);

    /**
     * 查询某个逻辑文档（doc_key）当前的生效版本；历史数据 doc_key 为空时按规范化文件名匹配并回填。
     *
     * @param docKey {@link com.henry.rag.utils.DocVersioning#docKey(String)} 生成的逻辑文档标识
     * @return 当前 ACTIVE 版本；不存在返回 null
     */
    AliOssFile findActiveByDocKey(String docKey);
}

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
     * 查询某个逻辑文档（doc_key）的最新版本（不限状态：ACTIVE / EXPIRED / SUPERSEDED 均算）；
     * 历史数据 doc_key 为空时按规范化文件名匹配并回填。
     *
     * @param docKey {@link com.henry.rag.utils.DocVersioning#docKey(String)} 生成的逻辑文档标识
     * @return 最新版本记录；不存在返回 null
     */
    AliOssFile findLatestByDocKey(String docKey);
}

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

    /**
     * 软删除：将资料移入回收站（状态置为 DELETED），不再参与检索与默认列表展示；
     * 原文件、向量、结构化表与历史引用保留，可调用 {@link #restoreFiles(List)} 恢复。
     */
    BaseResponse deleteFiles(List<Long> ids);

    /**
     * 从回收站恢复资料为 ACTIVE；仅允许恢复该逻辑文档的最新版本，原有效期已过则重置为长期有效。
     */
    BaseResponse restoreFiles(List<Long> ids);

    /**
     * 彻底删除回收站中的资料：清理向量、OSS 原文件、结构化表、生命周期提醒与记录，不可恢复。
     */
    BaseResponse purgeFiles(List<Long> ids);

    BaseResponse downloadFiles(List<Long> ids);

    /**
     * 查询某个资料的全部版本（按版本号倒序，含已下线/已过期/已删除的历史版本）。
     *
     * @param fileId 任一版本的文件 ID
     * @return 同一逻辑文档的版本列表
     */
    List<AliOssFile> listVersions(Long fileId);

    /**
     * 查询某个逻辑文档（doc_key）的最新版本（不限状态：ACTIVE / EXPIRED / SUPERSEDED 均算）；
     * 历史数据 doc_key 为空时按规范化文件名匹配并回填。
     *
     * @param docKey {@link com.henry.rag.utils.DocVersioning#docKey(String)} 生成的逻辑文档标识
     * @return 最新版本记录；不存在返回 null
     */
    AliOssFile findLatestByDocKey(String docKey);
}

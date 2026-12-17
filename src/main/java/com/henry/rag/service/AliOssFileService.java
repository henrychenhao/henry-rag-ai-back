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
}

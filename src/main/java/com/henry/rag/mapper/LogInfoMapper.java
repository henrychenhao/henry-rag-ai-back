package com.henry.rag.mapper;

import com.henry.rag.entity.LogInfo;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
* @author Henry
* @description 针对表【log_info】的数据库操作Mapper
* @createDate 2025-03-03 21:48:26
* @Entity com.Henry.rag.entity.LogInfo
*/

@Mapper
public interface LogInfoMapper extends BaseMapper<LogInfo> {

}





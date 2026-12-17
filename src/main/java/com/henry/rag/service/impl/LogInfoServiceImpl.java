package com.henry.rag.service.impl;

import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.henry.rag.entity.LogInfo;
import com.henry.rag.mapper.LogInfoMapper;
import com.henry.rag.service.LogInfoService;
import org.springframework.stereotype.Service;

/**
* @author Henry
* @description 针对表【log_info】的数据库操作Service实现
* @createDate 2025-03-03 21:48:26
*/
@Service
public class LogInfoServiceImpl extends ServiceImpl<LogInfoMapper, LogInfo>
    implements LogInfoService {

}





package com.henry.rag.service;

import com.henry.rag.common.PageResult;
import com.henry.rag.entity.WordFrequency;
import com.baomidou.mybatisplus.extension.service.IService;
import com.henry.rag.pojo.dto.WordFrequencyPageQueryDTO;

/**
* @author Henry
* @description 针对表【word_frequency】的数据库操作Service
* @createDate 2025-03-06 15:56:07
*/
public interface WordFrequencyService extends IService<WordFrequency> {

    PageResult pageQuery(WordFrequencyPageQueryDTO queryDTO);
}

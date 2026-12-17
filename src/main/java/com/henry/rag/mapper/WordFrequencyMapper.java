package com.henry.rag.mapper;

import com.henry.rag.entity.WordFrequency;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
* @author Henry
* @description 针对表【word_frequency】的数据库操作Mapper
* @createDate 2025-03-06 15:56:07
* @Entity com.Henry.rag.entity.WordFrequency
*/

@Mapper
public interface WordFrequencyMapper extends BaseMapper<WordFrequency> {

}





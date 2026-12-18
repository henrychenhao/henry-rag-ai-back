package com.henry.rag.service;

import com.henry.rag.entity.SensitiveWord;
import com.baomidou.mybatisplus.extension.service.IService;

import java.util.Optional;

/**
* @author Henry
* @description 针对表【sensitive_word】的数据库操作Service
*/
public interface SensitiveWordService extends IService<SensitiveWord> {

    /**
     * 在文本中查找第一个命中的「启用状态」敏感词
     *
     * @param text 待检查文本（用户提问）
     * @return 命中的敏感词；未命中返回 empty
     */
    Optional<SensitiveWord> findFirstHit(String text);

    /**
     * 判断敏感词是否已存在（新增去重用）
     *
     * @param word 敏感词
     * @return 已存在返回 true
     */
    boolean existsByWord(String word);
}

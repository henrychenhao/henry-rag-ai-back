package com.henry.rag.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.henry.rag.entity.SensitiveWord;
import com.henry.rag.service.SensitiveWordService;
import com.henry.rag.mapper.SensitiveWordMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/**
* @author Henry
* @description 针对表【sensitive_word】的数据库操作Service实现
*/
@Service
public class SensitiveWordServiceImpl extends ServiceImpl<SensitiveWordMapper, SensitiveWord>
    implements SensitiveWordService {

    /** 启用状态的标记值（status 为 String："1" 启用 / 其他禁用） */
    private static final String STATUS_ACTIVE = "1";

    @Override
    public Optional<SensitiveWord> findFirstHit(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        List<SensitiveWord> activeWords = this.list(new LambdaQueryWrapper<SensitiveWord>()
                .eq(SensitiveWord::getStatus, STATUS_ACTIVE)
                .select(SensitiveWord::getWord));
        for (SensitiveWord word : activeWords) {
            if (text.contains(word.getWord())) {
                return Optional.of(word);
            }
        }
        return Optional.empty();
    }

    @Override
    public boolean existsByWord(String word) {
        if (word == null || word.isBlank()) {
            return false;
        }
        return this.count(new LambdaQueryWrapper<SensitiveWord>()
                .eq(SensitiveWord::getWord, word.strip())) > 0;
    }
}

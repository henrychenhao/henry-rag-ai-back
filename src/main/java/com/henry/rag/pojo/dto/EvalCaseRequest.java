package com.henry.rag.pojo.dto;

import lombok.Data;

import java.util.List;

/**
 * 评估用例新增 / 编辑请求
 */
@Data
public class EvalCaseRequest {
    private Long id;
    private String question;
    private String category;
    /** 期望命中的来源文件名列表 */
    private List<String> expectedFiles;
    /** 期望答案中出现的关键词 / 数字列表 */
    private List<String> expectedKeywords;
    /** 是否知识库无答案（用于拒答校验） */
    private Boolean unanswerable;
    /** 是否启用 */
    private Boolean enabled;
    private String remark;
}

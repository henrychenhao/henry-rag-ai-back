package com.henry.rag.pojo.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;
import java.util.List;

/**
 * 评估用例展示对象
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EvalCaseVO {
    private Long id;
    private String question;
    private String category;
    private List<String> expectedFiles;
    private List<String> expectedKeywords;
    private boolean unanswerable;
    private boolean enabled;
    private String remark;
    private Date createTime;
    private Date updateTime;
}

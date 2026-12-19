package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

/**
 * 结构化数据注册表：记录从知识库文档中抽取出的结构化表（如学生花名册、CSV 表格），
 * 供 Text-to-SQL 路由选择表并生成字段说明。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@TableName(value = "structured_data")
public class StructuredData {
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 来源文件 ID（ali_oss_file.id） */
    private Long fileId;

    /** 结构化表名（MySQL 物理表，如 kb_data_123） */
    private String tableName;

    /** 展示名称（如「学生分班名单」） */
    private String displayName;

    /** 表说明（供路由与 LLM 理解数据含义） */
    private String description;

    /** 字段信息 JSON 数组 */
    private String fieldInfo;

    /** 数据行数 */
    private Integer rowCount;

    /** 物理表是否已创建 */
    private Boolean tableCreated;

    private Date createTime;

    private Date updateTime;
}

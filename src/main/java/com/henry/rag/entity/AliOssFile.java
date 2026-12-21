package com.henry.rag.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Date;

/**
 * @TableName ali_oss_file
 */
@TableName(value ="ali_oss_file")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AliOssFile {
    /**
     * 主键id
     */
    @TableId
    private Integer id;

    /**
     * 文件名
     */
    private String fileName;

    /**
     * 逻辑文档标识（规范化文件名；同一 doc_key 视为同一份资料的不同版本）
     */
    private String docKey;

    /**
     * 同一 doc_key 下的版本号，从 1 递增
     */
    private Integer version;

    /**
     * 状态：ACTIVE 生效 / SUPERSEDED 被新版本替代 / EXPIRED 过期 / ARCHIVED 归档
     */
    private String docStatus;

    /**
     * 上一版本文件 ID
     */
    private Integer prevVersionId;

    /**
     * 原始文件内容 SHA-256，用于识别内容是否变化
     */
    private String contentHash;

    /**
     * 生效时间
     */
    private Date effectiveFrom;

    /**
     * 失效时间（为空表示长期有效）
     */
    private Date effectiveTo;

    /**
     * 复核周期（天）
     */
    private Integer reviewCycleDays;

    /**
     * 资料负责人
     */
    private String owner;

    /**
     * 上传人用户 ID（所有者，可管理该资料）
     */
    private Long uploaderId;

    /**
     * 链接地址
     */
    private String url;

    /**
     * 该文件分割出的多段向量文本ID
     */
    private String vectorId;

    /**
     * 分片策略（ChunkingStrategy 枚举名）
     */
    private String chunkStrategy;

    /**
     * 分片数量
     */
    private Integer chunkCount;

    /**
     * 创建时间
     */
    private Date createTime;

    /**
     * 更新时间
     */
    private Date updateTime;
}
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
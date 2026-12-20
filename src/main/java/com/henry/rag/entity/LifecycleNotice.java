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
 * 资料生命周期提醒（临期 / 已过期），供知识库页面展示待处理提醒。
 *
 * @TableName kb_lifecycle_notice
 */
@TableName(value = "kb_lifecycle_notice")
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class LifecycleNotice {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 对应 ali_oss_file.id */
    private Long fileId;

    /** 文件名（冗余，便于提醒列表直接展示） */
    private String fileName;

    /** 逻辑文档标识 */
    private String docKey;

    /** 版本号 */
    private Integer version;

    /** 提醒类型：EXPIRING 临期 / EXPIRED 已过期 */
    private String noticeType;

    /** 到期时间 */
    private Date dueDate;

    /** 资料负责人 */
    private String owner;

    /** 提醒文案 */
    private String message;

    /** 处理状态：PENDING 待处理 / DONE 已处理 / CLOSED 已关闭 */
    private String status;

    /** 处理动作：RENEW 续期 / OFFLINE 下线 / SUPERSEDED 被新版本替代 */
    private String handleAction;

    private Date createTime;

    private Date updateTime;
}

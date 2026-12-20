package com.henry.rag.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.AliOssFile;
import com.henry.rag.entity.LifecycleNotice;
import com.henry.rag.mapper.AliOssFileMapper;
import com.henry.rag.mapper.LifecycleNoticeMapper;
import com.henry.rag.pojo.vo.LifecycleScanVO;
import com.henry.rag.utils.DocLifecyclePolicy;
import com.henry.rag.utils.DocVersioning;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 资料生命周期服务：到期扫描（自动过期 / 临期提醒）、续期、下线，
 * 以及被新版本替代时关闭旧提醒。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KbLifecycleService {

    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    private final AliOssFileMapper aliOssFileMapper;
    private final LifecycleNoticeMapper noticeMapper;
    private final JdbcTemplate jdbcTemplate;

    @Value("${kb.lifecycle.remind-days:" + DocLifecyclePolicy.DEFAULT_REMIND_DAYS + "}")
    private int remindDays = DocLifecyclePolicy.DEFAULT_REMIND_DAYS;

    /**
     * 启动时确保提醒表存在（幂等），与 sql/migration-20261220-lifecycle-notice.sql 保持一致。
     */
    @PostConstruct
    public void ensureTable() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `kb_lifecycle_notice` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `file_id` BIGINT NOT NULL COMMENT '对应 ali_oss_file.id',
                      `file_name` VARCHAR(255) NULL COMMENT '文件名',
                      `doc_key` VARCHAR(512) NULL COMMENT '逻辑文档标识',
                      `version` INT NULL COMMENT '版本号',
                      `notice_type` VARCHAR(16) NOT NULL COMMENT 'EXPIRING 临期 / EXPIRED 已过期',
                      `due_date` DATETIME NULL COMMENT '到期时间',
                      `owner` VARCHAR(64) NULL COMMENT '资料负责人',
                      `message` VARCHAR(500) NULL COMMENT '提醒文案',
                      `status` VARCHAR(16) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING 待处理 / DONE 已处理 / CLOSED 已关闭',
                      `handle_action` VARCHAR(32) NULL COMMENT 'RENEW 续期 / OFFLINE 下线 / SUPERSEDED 被新版替代',
                      `create_time` DATETIME NULL,
                      `update_time` DATETIME NULL,
                      PRIMARY KEY (`id`),
                      KEY `idx_file_status` (`file_id`, `status`),
                      KEY `idx_status_due` (`status`, `due_date`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='资料生命周期提醒'
                    """);
        } catch (Exception e) {
            log.warn("初始化 kb_lifecycle_notice 表失败（到期提醒暂不可用）: {}", e.getMessage());
        }
    }

    /**
     * 扫描全部资料：到期的自动置为 EXPIRED 并生成过期提醒；临期（默认 7 天内）生成/更新临期提醒。
     */
    public LifecycleScanVO scan() {
        Date now = new Date();
        int window = remindDays > 0 ? remindDays : DocLifecyclePolicy.DEFAULT_REMIND_DAYS;
        int expired = 0;
        int reminded = 0;
        List<AliOssFile> files;
        try {
            files = aliOssFileMapper.selectList(new LambdaQueryWrapper<AliOssFile>()
                    .isNotNull(AliOssFile::getEffectiveTo).or().isNotNull(AliOssFile::getReviewCycleDays));
        } catch (Exception e) {
            log.warn("读取待扫描资料失败: {}", e.getMessage());
            files = List.of();
        }
        for (AliOssFile file : files) {
            try {
                if (file.getId() == null || !DocLifecyclePolicy.isActiveStatus(file.getDocStatus())) {
                    continue;
                }
                Date due = DocLifecyclePolicy.nextDueDate(file);
                if (due == null) {
                    continue;
                }
                if (!due.after(now)) {
                    file.setDocStatus(DocVersioning.STATUS_EXPIRED);
                    file.setUpdateTime(now);
                    aliOssFileMapper.updateById(file);
                    // 临期提醒已被实际过期取代，直接关闭
                    closePendingNotices(fileId(file), DocLifecyclePolicy.NOTICE_EXPIRING,
                            DocLifecyclePolicy.NOTICE_CLOSED, null);
                    upsertPendingNotice(file, DocLifecyclePolicy.NOTICE_EXPIRED, due,
                            "资料「" + file.getFileName() + "」已于 " + formatDate(due) + " 过期，已自动停止参与检索，请续期或重新上传新版本",
                            now);
                    expired++;
                } else if (DocLifecyclePolicy.shouldRemind(file, now, window)) {
                    long days = DocLifecyclePolicy.daysUntil(due, now);
                    upsertPendingNotice(file, DocLifecyclePolicy.NOTICE_EXPIRING, due,
                            "资料「" + file.getFileName() + "」将于 " + formatDate(due) + " 到期（剩余 " + days + " 天），请及时续期或上传新版本",
                            now);
                    reminded++;
                }
            } catch (Exception e) {
                log.warn("扫描资料 {} 生命周期失败: {}", file.getId(), e.getMessage());
            }
        }
        return LifecycleScanVO.builder()
                .expiredCount(expired)
                .remindedCount(reminded)
                .scannedAt(now)
                .build();
    }

    /**
     * 续期：设置新的失效时间并恢复为 ACTIVE，同时关闭该资料的待处理提醒。
     * 已被新版本替代（SUPERSEDED）或已归档（ARCHIVED）的资料不能续期。
     */
    public String renew(List<Long> ids, Date effectiveTo, Integer reviewCycleDays, String owner) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("请选择要续期的资料");
        }
        Date now = new Date();
        if (effectiveTo != null && !effectiveTo.after(now)) {
            throw new IllegalArgumentException("新的失效时间必须晚于当前时间");
        }
        int renewed = 0;
        int skipped = 0;
        Date firstNewTo = null;
        for (Long id : ids) {
            AliOssFile file = id == null ? null : aliOssFileMapper.selectById(id);
            if (file == null || isReplacedOrArchived(file)) {
                skipped++;
                continue;
            }
            Date newTo = effectiveTo;
            if (newTo == null) {
                int days = reviewCycleDays != null && reviewCycleDays > 0
                        ? reviewCycleDays
                        : (file.getReviewCycleDays() != null && file.getReviewCycleDays() > 0
                           ? file.getReviewCycleDays() : DocLifecyclePolicy.DEFAULT_RENEW_DAYS);
                newTo = new Date(now.getTime() + days * DAY_MS);
            }
            file.setEffectiveTo(newTo);
            if (reviewCycleDays != null && reviewCycleDays > 0) {
                file.setReviewCycleDays(reviewCycleDays);
            }
            if (owner != null && !owner.isBlank()) {
                file.setOwner(owner.trim());
            }
            file.setDocStatus(DocVersioning.STATUS_ACTIVE);
            file.setUpdateTime(now);
            aliOssFileMapper.updateById(file);
            closeNoticesForFile(fileId(file), DocLifecyclePolicy.ACTION_RENEW);
            if (firstNewTo == null) {
                firstNewTo = newTo;
            }
            renewed++;
        }
        if (renewed == 0) {
            return "没有可续期的资料（已被新版本替代或已归档的资料不能续期）";
        }
        StringBuilder msg = new StringBuilder("已续期 ").append(renewed).append(" 份资料");
        if (renewed == 1 && firstNewTo != null) {
            msg.append("，新的失效时间为 ").append(formatDate(firstNewTo));
        }
        if (skipped > 0) {
            msg.append("；跳过 ").append(skipped).append(" 份（已被替代/已归档）");
        }
        return msg.toString();
    }

    /**
     * 下线：立即停止生效（置为 EXPIRED），保留向量与 OSS，续期后可恢复；待处理提醒随之下线关闭。
     */
    public String offline(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            throw new IllegalArgumentException("请选择要下线的资料");
        }
        Date now = new Date();
        int offlined = 0;
        int skipped = 0;
        for (Long id : ids) {
            AliOssFile file = id == null ? null : aliOssFileMapper.selectById(id);
            if (file == null || isReplacedOrArchived(file)) {
                skipped++;
                continue;
            }
            file.setDocStatus(DocVersioning.STATUS_EXPIRED);
            file.setEffectiveTo(now);
            file.setUpdateTime(now);
            aliOssFileMapper.updateById(file);
            closeNoticesForFile(fileId(file), DocLifecyclePolicy.ACTION_OFFLINE);
            offlined++;
        }
        if (offlined == 0) {
            return "没有可下线的资料（已被新版本替代或已归档的资料无需下线）";
        }
        StringBuilder msg = new StringBuilder("已下线 ").append(offlined).append(" 份资料");
        if (skipped > 0) {
            msg.append("；跳过 ").append(skipped).append(" 份（已被替代/已归档）");
        }
        return msg.toString();
    }

    /**
     * 关闭某份资料的全部待处理提醒（续期/下线/被新版本替代时调用）。
     */
    public void closeNoticesForFile(Long fileId, String action) {
        closePendingNotices(fileId, null, DocLifecyclePolicy.NOTICE_DONE, action);
    }

    /**
     * 查询提醒：status 为空默认 PENDING，传 ALL 查全部（最多 100 条）。
     */
    public List<LifecycleNotice> listNotices(String status) {
        String st = status == null || status.isBlank()
                ? DocLifecyclePolicy.NOTICE_PENDING : status.trim().toUpperCase(Locale.ROOT);
        LambdaQueryWrapper<LifecycleNotice> wrapper = new LambdaQueryWrapper<>();
        if (!"ALL".equals(st)) {
            wrapper.eq(LifecycleNotice::getStatus, st);
        }
        wrapper.orderByAsc(LifecycleNotice::getDueDate).orderByDesc(LifecycleNotice::getId).last("LIMIT 100");
        List<LifecycleNotice> list = noticeMapper.selectList(wrapper);
        return list == null ? new ArrayList<>() : list;
    }

    private void upsertPendingNotice(AliOssFile file, String type, Date due, String message, Date now) {
        Long fileId = fileId(file);
        List<LifecycleNotice> pending = noticeMapper.selectList(new LambdaQueryWrapper<LifecycleNotice>()
                .eq(LifecycleNotice::getFileId, fileId)
                .eq(LifecycleNotice::getNoticeType, type)
                .eq(LifecycleNotice::getStatus, DocLifecyclePolicy.NOTICE_PENDING)
                .orderByDesc(LifecycleNotice::getId)
                .last("LIMIT 1"));
        LifecycleNotice existing = pending == null || pending.isEmpty() ? null : pending.get(0);
        if (existing != null) {
            existing.setFileName(file.getFileName());
            existing.setDocKey(file.getDocKey());
            existing.setVersion(file.getVersion());
            existing.setDueDate(due);
            existing.setOwner(file.getOwner());
            existing.setMessage(message);
            existing.setUpdateTime(now);
            noticeMapper.updateById(existing);
            return;
        }
        noticeMapper.insert(LifecycleNotice.builder()
                .fileId(fileId)
                .fileName(file.getFileName())
                .docKey(file.getDocKey())
                .version(file.getVersion())
                .noticeType(type)
                .dueDate(due)
                .owner(file.getOwner())
                .message(message)
                .status(DocLifecyclePolicy.NOTICE_PENDING)
                .createTime(now)
                .updateTime(now)
                .build());
    }

    private void closePendingNotices(Long fileId, String noticeType, String newStatus, String action) {
        if (fileId == null) {
            return;
        }
        LambdaQueryWrapper<LifecycleNotice> wrapper = new LambdaQueryWrapper<LifecycleNotice>()
                .eq(LifecycleNotice::getFileId, fileId)
                .eq(LifecycleNotice::getStatus, DocLifecyclePolicy.NOTICE_PENDING);
        if (noticeType != null) {
            wrapper.eq(LifecycleNotice::getNoticeType, noticeType);
        }
        List<LifecycleNotice> pending = noticeMapper.selectList(wrapper);
        if (pending == null || pending.isEmpty()) {
            return;
        }
        Date now = new Date();
        for (LifecycleNotice notice : pending) {
            notice.setStatus(newStatus);
            notice.setHandleAction(action);
            notice.setUpdateTime(now);
            noticeMapper.updateById(notice);
        }
    }

    private static boolean isReplacedOrArchived(AliOssFile file) {
        String status = file.getDocStatus();
        return DocVersioning.STATUS_SUPERSEDED.equalsIgnoreCase(status)
                || DocVersioning.STATUS_ARCHIVED.equalsIgnoreCase(status);
    }

    private static Long fileId(AliOssFile file) {
        return file == null || file.getId() == null ? null : file.getId().longValue();
    }

    private static String formatDate(Date date) {
        return date == null ? "" : new SimpleDateFormat("yyyy-MM-dd HH:mm").format(date);
    }
}

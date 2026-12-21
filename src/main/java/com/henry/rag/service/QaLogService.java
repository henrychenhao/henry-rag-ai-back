package com.henry.rag.service;

import com.alibaba.fastjson2.JSON;
import com.alibaba.fastjson2.JSONArray;
import com.alibaba.fastjson2.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.henry.rag.entity.QaLog;
import com.henry.rag.mapper.QaLogMapper;
import com.henry.rag.pojo.vo.OnlineMetricsVO;
import com.henry.rag.utils.EvalMetrics;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 线上问答观测：记录每次问答的路由、引用、拒答、校验结果与用户反馈，并汇总线上质量指标。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QaLogService {

    private static final long DAY_MS = 24L * 60 * 60 * 1000;

    private final QaLogMapper qaLogMapper;
    private final JdbcTemplate jdbcTemplate;

    @PostConstruct
    public void ensureTable() {
        try {
            jdbcTemplate.execute("""
                    CREATE TABLE IF NOT EXISTS `kb_qa_log` (
                      `id` BIGINT NOT NULL AUTO_INCREMENT,
                      `user_id` BIGINT NULL,
                      `session_id` BIGINT NULL,
                      `question` VARCHAR(1000) NULL,
                      `mode` VARCHAR(32) NULL,
                      `answered` TINYINT NOT NULL DEFAULT 0,
                      `has_citation` TINYINT NOT NULL DEFAULT 0,
                      `refused` TINYINT NOT NULL DEFAULT 0,
                      `reference_count` INT NULL DEFAULT 0,
                      `grounding_status` VARCHAR(16) NULL,
                      `grounding_issue_count` INT NULL DEFAULT 0,
                      `latency_ms` INT NULL,
                      `feedback` VARCHAR(16) NULL,
                      `feedback_note` VARCHAR(500) NULL,
                      `feedback_time` DATETIME NULL,
                      `create_time` DATETIME NULL,
                      PRIMARY KEY (`id`),
                      KEY `idx_qa_create_time` (`create_time`),
                      KEY `idx_qa_session` (`session_id`)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci COMMENT='线上问答观测日志'
                    """);
        } catch (Exception e) {
            log.warn("初始化 kb_qa_log 表失败（线上指标暂不可用）: {}", e.getMessage());
        }
    }

    /**
     * 问答开始时落一条日志并返回 ID（用于随 SSE 的 qa 事件回传前端绑定反馈）。
     * 记录失败不影响问答主流程，返回 null。
     */
    public Long start(Long userId, Long sessionId, String question) {
        try {
            QaLog log = QaLog.builder()
                    .userId(userId)
                    .sessionId(sessionId)
                    .question(question == null ? null : truncate(question, 1000))
                    .answered(0)
                    .hasCitation(0)
                    .refused(0)
                    .referenceCount(0)
                    .groundingIssueCount(0)
                    .createTime(new Date())
                    .build();
            qaLogMapper.insert(log);
            return log.getId();
        } catch (Exception e) {
            log.warn("记录问答日志失败（不影响回答）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 问答结束时回填路由、引用、拒答、校验与耗时。
     */
    public void finish(Long id, String metaJson, String groundingJson, String answer, long latencyMs) {
        if (id == null) {
            return;
        }
        try {
            boolean refusal = EvalMetrics.isRefusal(answer);
            boolean blank = answer == null || answer.isBlank();
            QaLog update = QaLog.builder()
                    .id(id)
                    .mode(parseMode(metaJson))
                    .referenceCount(parseReferenceCount(metaJson))
                    .groundingStatus(parseGroundingStatus(groundingJson))
                    .groundingIssueCount(parseGroundingIssues(groundingJson))
                    .answered(!blank && !refusal ? 1 : 0)
                    .refused(refusal ? 1 : 0)
                    .hasCitation(EvalMetrics.hasCitation(answer) ? 1 : 0)
                    .latencyMs((int) Math.min(Integer.MAX_VALUE, Math.max(0, latencyMs)))
                    .build();
            qaLogMapper.updateById(update);
        } catch (Exception e) {
            log.warn("回填问答日志失败（不影响回答）: {}", e.getMessage());
        }
    }

    /**
     * 保存点赞 / 点踩反馈。
     */
    public boolean feedback(Long id, String rating, String note) {
        if (id == null) {
            return false;
        }
        String normalized = rating == null ? "" : rating.trim().toUpperCase();
        if (!"UP".equals(normalized) && !"DOWN".equals(normalized)) {
            throw new IllegalArgumentException("rating 只能是 UP 或 DOWN");
        }
        QaLog existing = qaLogMapper.selectById(id);
        if (existing == null) {
            return false;
        }
        QaLog update = QaLog.builder()
                .id(id)
                .feedback(normalized)
                .feedbackNote(note == null || note.isBlank() ? null : truncate(note.trim(), 500))
                .feedbackTime(new Date())
                .build();
        qaLogMapper.updateById(update);
        return true;
    }

    public QaLog findById(Long id) {
        return id == null ? null : qaLogMapper.selectById(id);
    }

    public List<QaLog> listSince(Date from) {
        LambdaQueryWrapper<QaLog> wrapper = new LambdaQueryWrapper<>();
        if (from != null) {
            wrapper.ge(QaLog::getCreateTime, from);
        }
        wrapper.orderByDesc(QaLog::getId);
        List<QaLog> logs = qaLogMapper.selectList(wrapper);
        return logs == null ? List.of() : logs;
    }

    /**
     * 汇总最近 N 天的线上质量指标。
     */
    public OnlineMetricsVO metrics(int days) {
        int d = Math.max(1, Math.min(days, 365));
        Date from = new Date(System.currentTimeMillis() - d * DAY_MS);
        List<QaLog> logs = listSince(from);
        long total = logs.size();
        long answered = 0;
        long refused = 0;
        long uncited = 0;
        long groundingPass = 0;
        long groundingWarn = 0;
        long feedbackCount = 0;
        long up = 0;
        long down = 0;
        long latencySum = 0;
        long latencyCount = 0;
        Map<String, Long> modeCounts = new LinkedHashMap<>();
        for (QaLog log : logs) {
            if (log == null) {
                continue;
            }
            boolean isRefused = log.getRefused() != null && log.getRefused() == 1;
            boolean isAnswered = log.getAnswered() != null && log.getAnswered() == 1;
            if (isRefused) {
                refused++;
            }
            if (isAnswered) {
                answered++;
                if (log.getHasCitation() == null || log.getHasCitation() == 0) {
                    uncited++;
                }
            }
            if ("PASS".equalsIgnoreCase(log.getGroundingStatus())) {
                groundingPass++;
            } else if ("WARN".equalsIgnoreCase(log.getGroundingStatus())) {
                groundingWarn++;
            }
            if (log.getFeedback() != null && !log.getFeedback().isBlank()) {
                feedbackCount++;
                if ("UP".equalsIgnoreCase(log.getFeedback())) {
                    up++;
                } else if ("DOWN".equalsIgnoreCase(log.getFeedback())) {
                    down++;
                }
            }
            if (log.getLatencyMs() != null && log.getLatencyMs() > 0) {
                latencySum += log.getLatencyMs();
                latencyCount++;
            }
            if (log.getMode() != null && !log.getMode().isBlank()) {
                modeCounts.merge(log.getMode(), 1L, Long::sum);
            }
        }
        return OnlineMetricsVO.builder()
                .days(d)
                .total(total)
                .answeredCount(answered)
                .refusedCount(refused)
                .uncitedCount(uncited)
                .uncitedRate(ratio(uncited, answered))
                .refusalRate(ratio(refused, total))
                .groundingPassCount(groundingPass)
                .groundingWarnCount(groundingWarn)
                .groundingWarnRate(ratio(groundingWarn, groundingPass + groundingWarn))
                .feedbackCount(feedbackCount)
                .upCount(up)
                .downCount(down)
                .upRate(ratio(up, feedbackCount))
                .avgLatencyMs(latencyCount == 0 ? 0.0 : round((double) latencySum / latencyCount))
                .modeCounts(modeCounts)
                .build();
    }

    private static double ratio(long numerator, long denominator) {
        if (denominator <= 0) {
            return 0.0;
        }
        return round((double) numerator / denominator);
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static String parseMode(String metaJson) {
        JSONObject meta = parseObject(metaJson);
        String mode = meta == null ? null : meta.getString("mode");
        return mode == null ? null : truncate(mode, 32);
    }

    private static int parseReferenceCount(String metaJson) {
        JSONObject meta = parseObject(metaJson);
        if (meta == null) {
            return 0;
        }
        JSONArray refs = meta.getJSONArray("references");
        if (refs != null) {
            return refs.size();
        }
        JSONArray sources = meta.getJSONArray("sources");
        return sources == null ? 0 : sources.size();
    }

    private static String parseGroundingStatus(String groundingJson) {
        JSONObject obj = parseObject(groundingJson);
        String status = obj == null ? null : obj.getString("status");
        return status == null ? null : truncate(status, 16);
    }

    private static int parseGroundingIssues(String groundingJson) {
        JSONObject obj = parseObject(groundingJson);
        if (obj == null) {
            return 0;
        }
        JSONArray issues = obj.getJSONArray("issues");
        return issues == null ? 0 : issues.size();
    }

    private static JSONObject parseObject(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return JSON.parseObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }
}

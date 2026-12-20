package com.henry.rag.service;

import com.alibaba.fastjson2.JSON;
import com.henry.rag.entity.LifecycleNotice;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 资料到期提醒推送：扫描产生新提醒后，若配置了群机器人 Webhook（钉钉 / 企业微信）则推送 Markdown 消息，
 * 未配置时仅记录日志，不依赖邮件服务器也能先跑起来。
 *
 * <p>配置项：{@code kb.lifecycle.webhook.url}（为空则只打日志）。</p>
 */
@Slf4j
@Component
public class LifecycleNotifier {

    private static final int MAX_ITEMS = 20;

    @Value("${kb.lifecycle.webhook.url:}")
    private String webhookUrl;

    /**
     * 推送新产生的到期提醒；任何异常只记录日志，不影响扫描主流程。
     */
    public void notifyNotices(List<LifecycleNotice> notices) {
        if (notices == null || notices.isEmpty()) {
            return;
        }
        try {
            String title = "资料到期提醒";
            StringBuilder markdown = new StringBuilder("### ").append(title).append("\n");
            int limit = Math.min(notices.size(), MAX_ITEMS);
            for (int i = 0; i < limit; i++) {
                LifecycleNotice notice = notices.get(i);
                markdown.append("- ").append(describe(notice));
                if (notice.getOwner() != null && !notice.getOwner().isBlank()) {
                    markdown.append("（负责人：").append(notice.getOwner()).append("）");
                }
                markdown.append("\n");
            }
            if (notices.size() > limit) {
                markdown.append("- 等共 ").append(notices.size()).append(" 条提醒，请登录知识库查看\n");
            }
            String content = markdown.toString();

            if (webhookUrl == null || webhookUrl.isBlank()) {
                log.info("[资料到期提醒] 未配置推送 Webhook，仅记录日志（共 {} 条）：{}", notices.size(), content.replace("\n", " | "));
                return;
            }

            Map<String, Object> markdownBody = new HashMap<>();
            markdownBody.put("title", title);
            markdownBody.put("text", content);
            // 企业微信群机器人使用 content 字段；钉钉使用 title + text，未识别字段会被忽略
            markdownBody.put("content", content);
            Map<String, Object> body = new HashMap<>();
            body.put("msgtype", "markdown");
            body.put("markdown", markdownBody);

            HttpRequest request = HttpRequest.newBuilder(URI.create(webhookUrl.trim()))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.toJSONString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build()
                    .send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                log.info("资料到期提醒已推送到 Webhook（共 {} 条）", notices.size());
            } else {
                log.warn("资料到期提醒推送失败: status={}, body={}", response.statusCode(), response.body());
            }
        } catch (Exception e) {
            log.warn("资料到期提醒推送异常: {}", e.getMessage());
        }
    }

    private static String describe(LifecycleNotice notice) {
        if (notice.getMessage() != null && !notice.getMessage().isBlank()) {
            return notice.getMessage();
        }
        String name = notice.getFileName() == null ? "未命名资料" : notice.getFileName();
        return "资料「" + name + "」" + (notice.getNoticeType() == null ? "需要处理" : notice.getNoticeType());
    }
}

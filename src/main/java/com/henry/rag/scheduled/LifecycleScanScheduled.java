package com.henry.rag.scheduled;

import com.henry.rag.pojo.vo.LifecycleScanVO;
import com.henry.rag.service.KbLifecycleService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 资料生命周期定时扫描：每日 09:00 检查到期与临期资料，自动过期并生成提醒。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LifecycleScanScheduled {

    private final KbLifecycleService kbLifecycleService;

    @Scheduled(cron = "${kb.lifecycle.scan-cron:0 0 9 * * ?}")
    public void scanLifecycle() {
        try {
            LifecycleScanVO result = kbLifecycleService.scan();
            log.info("资料生命周期扫描完成：过期 {} 份，临期提醒 {} 份", result.getExpiredCount(), result.getRemindedCount());
        } catch (Exception e) {
            log.error("资料生命周期扫描失败", e);
        }
    }
}

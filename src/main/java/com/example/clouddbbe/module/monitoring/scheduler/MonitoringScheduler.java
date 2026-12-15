package com.example.clouddbbe.module.monitoring.scheduler;

import com.example.clouddbbe.module.monitoring.service.MonitoringService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MonitoringScheduler {

    private final MonitoringService monitoringService;

    // Ghi nhận CPU/RAM máy chủ mỗi 5 phút cho biểu đồ 1h / 6h / 24h
    @Scheduled(fixedRate = 5 * 60 * 1000L, initialDelay = 5 * 60 * 1000L)
    public void sampleHostMetrics() {
        monitoringService.recordHostMetricsSnapshot();
    }

    // Thu thập CPU/RAM container vào bảng resources_history định kỳ mỗi 30 phút
    @Scheduled(fixedRate = 30 * 60 * 1000L, initialDelay = 15 * 1000L)
    public void collectContainerMetrics() {
        monitoringService.collectAllContainerMetrics();
    }
}
package com.example.clouddbbe.module.monitoring.scheduler;

import com.example.clouddbbe.module.monitoring.service.MonitoringService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class MonitoringScheduler {

    private final MonitoringService monitoringService;

    // Quét CPU/RAM máy chủ định kỳ (lưu RAM)
    @Scheduled(fixedRateString = "${app.monitoring.host-interval-ms:300000}")
    public void scheduleHostMetrics() {
        monitoringService.recordHostMetricsSnapshot();
    }

    // Quét CPU/RAM toàn bộ container đang chạy vào bảng resources_history
    @Scheduled(
            fixedRateString = "${app.monitoring.container-interval-ms:1800000}",
            initialDelayString = "${app.monitoring.container-initial-delay-ms:30000}"
    )
    public void scheduleContainerMetrics() {
        monitoringService.collectAllContainerMetrics();
    }

    // Quét dung lượng ổ đĩa container vào cột used_storage của bảng databases
    @Scheduled(
            fixedRateString = "${app.monitoring.storage-interval-ms:600000}",
            initialDelayString = "${app.monitoring.storage-initial-delay-ms:60000}"
    )
    public void scheduleContainerStorage() {
        monitoringService.collectAllContainerStorage();
    }
}

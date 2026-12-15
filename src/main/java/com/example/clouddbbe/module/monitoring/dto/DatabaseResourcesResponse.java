package com.example.clouddbbe.module.monitoring.dto;

import java.time.LocalDateTime;
import java.util.List;

public record DatabaseResourcesResponse(
        Integer databaseId,
        String status,
        double cpuLimitCores,
        double cpuPercent,
        double cpuUsedCores,
        double ramLimitGb,
        double ramPercent,
        double ramUsedGb,
        double storageLimitGb,
        double storageUsedGb,
        double storagePercent,
        LocalDateTime updatedAt,
        List<ResourceHistoryPoint> history
) {
    public record ResourceHistoryPoint(
            String label,
            LocalDateTime timestamp,
            double cpuPercent,
            double ramPercent
    ) {}
}

package com.example.clouddbbe.module.monitoring.dto;

import java.time.LocalDateTime;

public record HostOverviewResponse(
        double cpuUsagePercent,
        double ramUsagePercent,
        double ramUsedGb,
        double ramTotalGb,
        long totalUsers,
        long totalDatabases,
        LocalDateTime updatedAt
) {}
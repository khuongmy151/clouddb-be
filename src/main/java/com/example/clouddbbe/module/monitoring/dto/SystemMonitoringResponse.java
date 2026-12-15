package com.example.clouddbbe.module.monitoring.dto;

import java.util.List;

public record SystemMonitoringResponse(
        HostOverviewResponse overview,
        HostChartResponse chart,
        List<TopDatabaseResponse> topDatabases
) {}
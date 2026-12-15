package com.example.clouddbbe.module.monitoring.service;

import com.example.clouddbbe.module.monitoring.dto.DatabaseResourcesResponse;
import com.example.clouddbbe.module.monitoring.dto.SystemMonitoringResponse;

public interface MonitoringService {

    SystemMonitoringResponse getSystemMonitoring(
            int periodHours,
            String sortBy,
            Integer idTypeDB,
            boolean refreshMetrics
    );

    void recordHostMetricsSnapshot();

    void collectAllContainerMetrics();

    void collectAllContainerStorage();

    DatabaseResourcesResponse getDatabaseResources(
            String currentUsername,
            Integer databaseId,
            int hours,
            boolean refresh
    );
}

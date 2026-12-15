package com.example.clouddbbe.module.monitoring.dto;

public record TopDatabaseResponse(
        Integer id,
        String name,
        Integer idTypeDB,
        String engineName,
        String ownerName,
        String status,
        double cpuPercent,
        double cpuUsedCores,
        double cpuLimitCores,
        double ramPercent,
        double ramUsedMb,
        double ramLimitMb,
        double storagePercent,
        double storageUsedGb,
        double storageLimitGb
) {}
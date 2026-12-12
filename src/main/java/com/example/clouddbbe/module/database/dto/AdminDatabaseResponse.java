package com.example.clouddbbe.module.database.dto;

import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import lombok.Builder;

import java.time.LocalDateTime;

@Builder
public record AdminDatabaseResponse(
        Integer id,
        String name,
        Integer idTypeDB,
        String engineName,
        String version,
        Integer idUser,
        String ownerUsername,
        String ownerFullname,
        String ownerEmail,
        DatabaseStatus status,
        Float cpuLimit,
        Float ramLimit,
        Float storageLimit,
        Float usedStorage,
        Float cpuUsage,
        Float ramUsage,
        Float storageUsagePercent,
        LocalDateTime metricsUpdatedAt,
        LocalDateTime createdAt
) {}
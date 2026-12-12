package com.example.clouddbbe.module.database.repository;

import java.time.LocalDateTime;

public interface AdminDatabaseProjection {
    Integer getId();
    String getName();
    Integer getIdTypeDB();
    String getEngineName();
    String getVersion();
    Integer getIdUser();
    String getOwnerUsername();
    String getOwnerFullname();
    String getOwnerEmail();
    String getStatus();
    Float getCpuLimit();
    Float getRamLimit();
    Float getStorageLimit();
    Float getUsedStorage();
    Float getCpuUsage();
    Float getRamUsage();
    LocalDateTime getMetricsUpdatedAt();
    LocalDateTime getCreatedAt();
}
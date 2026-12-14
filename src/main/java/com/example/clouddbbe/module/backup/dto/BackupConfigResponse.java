package com.example.clouddbbe.module.backup.dto;

import java.time.LocalDate;

public record BackupConfigResponse(
        Integer idTypeDB,
        String name,
        Boolean isActive,
        String backupTime,      // định dạng "HH:mm" cho input type="time"
        Integer retentionDays,
        LocalDate lastBackupDate
) {}
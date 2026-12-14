package com.example.clouddbbe.module.backup.dto;

import com.example.clouddbbe.module.backup.entity.BackupStatus;

import java.time.LocalDateTime;

public record BackupResponse(
        Integer id,
        Integer idDB,
        String fileName,
        Float fileSizeMb,
        BackupStatus status,
        LocalDateTime createdAt
) {}
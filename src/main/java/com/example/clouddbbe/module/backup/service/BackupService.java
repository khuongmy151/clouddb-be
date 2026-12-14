package com.example.clouddbbe.module.backup.service;

import com.example.clouddbbe.module.backup.dto.BackupResponse;
import org.springframework.core.io.Resource;

import java.util.List;

public interface BackupService {

    record DownloadBackupResult(String fileName, Resource resource, long contentLength) {}

    List<BackupResponse> getBackupsForDatabase(String currentUsername, Integer databaseId);

    DownloadBackupResult downloadBackup(String currentUsername, Integer databaseId, Integer backupId);

    void restoreBackup(String currentUsername, Integer databaseId, Integer backupId);

    void runScheduledBatchForType(Integer idTypeDB);
}
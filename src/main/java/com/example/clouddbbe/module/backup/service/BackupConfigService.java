package com.example.clouddbbe.module.backup.service;

import com.example.clouddbbe.module.backup.dto.BackupConfigResponse;
import com.example.clouddbbe.module.backup.dto.UpdateBackupConfigRequest;

import java.util.List;

public interface BackupConfigService {

    List<BackupConfigResponse> getAllConfigs();

    BackupConfigResponse updateConfig(Integer idTypeDB, UpdateBackupConfigRequest request);
}
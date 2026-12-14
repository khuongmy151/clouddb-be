package com.example.clouddbbe.module.backup.controller;

import com.example.clouddbbe.module.backup.dto.BackupConfigResponse;
import com.example.clouddbbe.module.backup.dto.UpdateBackupConfigRequest;
import com.example.clouddbbe.module.backup.service.impl.BackupConfigServiceImpl;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/backups/configs")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class BackupConfigController {

    private final BackupConfigServiceImpl backupConfigService;

    @GetMapping
    public ResponseEntity<List<BackupConfigResponse>> getAllConfigs() {
        return ResponseEntity.ok(backupConfigService.getAllConfigs());
    }

    @PutMapping("/{idTypeDB}")
    public ResponseEntity<BackupConfigResponse> updateConfig(
            @PathVariable Integer idTypeDB,
            @Valid @RequestBody UpdateBackupConfigRequest request
    ) {
        return ResponseEntity.ok(backupConfigService.updateConfig(idTypeDB, request));
    }
}
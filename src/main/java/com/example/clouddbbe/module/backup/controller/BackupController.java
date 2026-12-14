package com.example.clouddbbe.module.backup.controller;

import com.example.clouddbbe.module.backup.dto.BackupResponse;
import com.example.clouddbbe.module.backup.service.impl.BackupServiceImpl;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/databases/{databaseId}/backups")
@RequiredArgsConstructor
public class BackupController {

    private final BackupServiceImpl backupService;

    @GetMapping
    public ResponseEntity<List<BackupResponse>> getBackups(
            Authentication authentication,
            @PathVariable Integer databaseId
    ) {
        return ResponseEntity.ok(
                backupService.getBackupsForDatabase(authentication.getName(), databaseId)
        );
    }

    @GetMapping("/{backupId}/download")
    public ResponseEntity<Resource> downloadBackup(
            Authentication authentication,
            @PathVariable Integer databaseId,
            @PathVariable Integer backupId
    ) {
        BackupServiceImpl.DownloadBackupResult result =
                backupService.downloadBackup(authentication.getName(), databaseId, backupId);

        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(result.contentLength())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + result.fileName() + "\"")
                .body(result.resource());
    }

    @PostMapping("/{backupId}/restore")
    public ResponseEntity restoreBackup(
            Authentication authentication,
            @PathVariable Integer databaseId,
            @PathVariable Integer backupId
    ) {
        backupService.restoreBackup(authentication.getName(), databaseId, backupId);
        return ResponseEntity.ok(Map.of("message", "Phục hồi dữ liệu thành công"));
    }
}
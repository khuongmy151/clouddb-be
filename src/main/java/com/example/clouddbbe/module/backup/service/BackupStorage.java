package com.example.clouddbbe.module.backup.service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;

public interface BackupStorage {

    record BackupTarget(String fileName, String relativePath, Path absolutePath) {}

    BackupTarget prepareTarget(
            String engineFolder,
            Integer dbId,
            String dbName,
            String extension,
            LocalDateTime timestamp
    ) throws IOException;

    Path resolveRelativePath(String relativePath);

    boolean deleteFileIfExists(String relativePath);
}
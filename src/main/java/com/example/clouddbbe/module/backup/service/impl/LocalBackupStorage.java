package com.example.clouddbbe.module.backup.service.impl;

import com.example.clouddbbe.module.backup.service.BackupStorage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.stream.Stream;

@Slf4j
@Service
public class LocalBackupStorage implements BackupStorage {

    private static final DateTimeFormatter DATE_DIR_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter FILE_TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private final Path rootDir;

    public LocalBackupStorage(@Value("${app.backup.storage-dir:./storage/backups}") String storageDir) {
        this.rootDir = Path.of(storageDir).toAbsolutePath().normalize();
    }

    @Override
    public BackupTarget prepareTarget(
            String engineFolder,
            Integer dbId,
            String dbName,
            String extension,
            LocalDateTime timestamp
    ) throws IOException {
        String safeEngine = sanitize(engineFolder);
        String safeDbName = sanitize(dbName);
        String dbFolder = "db_" + dbId + "_" + safeDbName;
        String dateFolder = timestamp.format(DATE_DIR_FMT);
        String fileName = safeDbName + "_" + timestamp.format(FILE_TS_FMT) + extension;

        Path dir = rootDir.resolve(safeEngine).resolve(dbFolder).resolve(dateFolder).normalize();
        assertInsideRoot(dir);
        Files.createDirectories(dir);

        Path absolutePath = dir.resolve(fileName).normalize();
        assertInsideRoot(absolutePath);

        String relativePath = String.join("/", safeEngine, dbFolder, dateFolder, fileName);
        return new BackupTarget(fileName, relativePath, absolutePath);
    }

    @Override
    public Path resolveRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return null;
        }
        Path resolved = rootDir.resolve(relativePath).normalize();
        assertInsideRoot(resolved);
        return resolved;
    }

    @Override
    public boolean deleteFileIfExists(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        try {
            Path target = resolveRelativePath(relativePath);
            if (target == null) {
                return false;
            }
            boolean deleted = Files.deleteIfExists(target);
            pruneEmptyParentDirs(target.getParent());
            return deleted;
        } catch (Exception e) {
            log.warn("Không thể xóa file backup {}: {}", relativePath, e.getMessage());
            return false;
        }
    }

    private void pruneEmptyParentDirs(Path dir) {
        Path current = dir;
        while (current != null && !current.equals(rootDir) && current.startsWith(rootDir)) {
            try (Stream<Path> entries = Files.list(current)) {
                if (entries.findAny().isPresent()) {
                    break;
                }
            } catch (IOException e) {
                break;
            }
            try {
                Files.deleteIfExists(current);
                current = current.getParent();
            } catch (IOException e) {
                break;
            }
        }
    }

    private void assertInsideRoot(Path path) {
        if (!path.startsWith(rootDir)) {
            throw new IllegalArgumentException("Đường dẫn backup nằm ngoài thư mục cho phép");
        }
    }

    private String sanitize(String input) {
        if (input == null || input.isBlank()) {
            return "unknown";
        }
        return input.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]", "_")
                .replaceAll("_+", "_");
    }
}
package com.example.clouddbbe.module.backup.service.impl;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.backup.dto.BackupResponse;
import com.example.clouddbbe.module.backup.entity.Backup;
import com.example.clouddbbe.module.backup.entity.BackupStatus;
import com.example.clouddbbe.module.backup.repository.BackupRepository;
import com.example.clouddbbe.module.backup.service.BackupService;
import com.example.clouddbbe.module.backup.service.BackupStorage;
import com.example.clouddbbe.module.backup.service.engine.DatabaseBackupEngine;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import com.example.clouddbbe.module.mail.service.MailService;
import com.example.clouddbbe.module.notification.entity.NotificationType;
import com.example.clouddbbe.module.notification.service.NotificationService;
import com.example.clouddbbe.module.user.entity.Role;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class BackupServiceImpl implements BackupService {

    private static final ZoneId VN_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DISPLAY_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");

    private final BackupRepository backupRepository;
    private final DatabaseRepository databaseRepository;
    private final TypeDatabaseRepository typeDatabaseRepository;
    private final UserRepository userRepository;
    private final BackupStorage backupStorage;
    private final List<DatabaseBackupEngine> backupEngines;
    private final ActivityLogService activityLogService;
    private final NotificationService notificationService;
    private final MailService mailService;

    private final Set<Integer> runningTypeIds = ConcurrentHashMap.newKeySet();
    private final Set<Integer> restoringDbIds = ConcurrentHashMap.newKeySet();

    @Value("${app.backup.mail-on-success:false}")
    private boolean mailOnSuccess;

    @Value("${app.backup.mail-on-cleanup:false}")
    private boolean mailOnCleanup;

    @Override
    @Transactional(readOnly = true)
    public List<BackupResponse> getBackupsForDatabase(String currentUsername, Integer databaseId) {
        AuthContext ctx = authorize(currentUsername, databaseId);
        return backupRepository.findByIdDBOrderByCreatedAtDesc(ctx.db().getId())
                .stream()
                .map(b -> new BackupResponse(
                        b.getId(),
                        b.getIdDB(),
                        b.getFileName(),
                        b.getFileSizeMb(),
                        b.getStatus(),
                        b.getCreatedAt()
                ))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DownloadBackupResult downloadBackup(String currentUsername, Integer databaseId, Integer backupId) {
        AuthContext ctx = authorize(currentUsername, databaseId);
        Backup backup = getValidSuccessBackup(ctx.db().getId(), backupId);
        Path filePath = resolveExistingBackupFile(backup);

        try {
            long size = Files.size(filePath);
            return new DownloadBackupResult(backup.getFileName(), new FileSystemResource(filePath), size);
        } catch (IOException e) {
            throw new BusinessException("Không thể đọc file sao lưu trên máy chủ", HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @Override
    public void restoreBackup(String currentUsername, Integer databaseId, Integer backupId) {
        AuthContext ctx = authorize(currentUsername, databaseId);
        Database db = ctx.db();
        User actor = ctx.user();

        if (db.getStatus() != DatabaseStatus.RUNNING || db.getContainerId() == null || db.getContainerId().isBlank()) {
            throw new BusinessException(
                    "Database phải ở trạng thái RUNNING mới có thể phục hồi dữ liệu",
                    HttpStatus.BAD_REQUEST
            );
        }

        Backup backup = getValidSuccessBackup(db.getId(), backupId);
        Path localBackupFile = resolveExistingBackupFile(backup);

        String engineName = typeDatabaseRepository.findById(db.getIdTypeDB())
                .map(TypeDatabase::getName)
                .orElse("");
        DatabaseBackupEngine engine = resolveEngineOrThrow(engineName);

        if (!restoringDbIds.add(db.getId())) {
            throw new BusinessException(
                    "Database này đang trong quá trình phục hồi. Vui lòng chờ hoàn tất.",
                    HttpStatus.CONFLICT
            );
        }

        try {
            engine.restore(db.getContainerId(), localBackupFile);

            String successMsg = String.format(
                    "Phục hồi thành công database %s từ bản sao lưu %s",
                    db.getName(), backup.getFileName()
            );
            activityLogService.logTargetDb(actor.getId(), db.getId(), ActionType.RESTORE_DB, successMsg);
            notifyOwner(db.getIdUser(), db.getId(), successMsg);
            log.info("Restore SUCCESS dbId={} ({}) từ backupId={}", db.getId(), db.getName(), backupId);
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("Restore FAILED dbId={} từ backupId={}: {}", db.getId(), backupId, e.getMessage(), e);
            String errMsg = String.format(
                    "Phục hồi database %s từ %s thất bại: %s",
                    db.getName(), backup.getFileName(), e.getMessage()
            );
            activityLogService.logTargetDb(actor.getId(), db.getId(), ActionType.RESTORE_DB, errMsg);
            throw new BusinessException("Phục hồi dữ liệu thất bại: " + e.getMessage(), HttpStatus.INTERNAL_SERVER_ERROR);
        } finally {
            restoringDbIds.remove(db.getId());
        }
    }

    @Override
    @Async("dockerTaskExecutor")
    public void runScheduledBatchForType(Integer idTypeDB) {
        if (!runningTypeIds.add(idTypeDB)) {
            log.warn("Đợt sao lưu cho idTypeDB={} vẫn đang chạy, bỏ qua lượt trùng.", idTypeDB);
            return;
        }

        try {
            TypeDatabase typeDb = typeDatabaseRepository.findById(idTypeDB).orElse(null);
            if (typeDb == null) {
                return;
            }

            DatabaseBackupEngine engine = findEngine(typeDb.getName());
            if (engine == null) {
                log.warn("Chưa có DatabaseBackupEngine hỗ trợ cho loại database '{}'", typeDb.getName());
                return;
            }

            int retentionDays = typeDb.getRetentionDays() != null ? typeDb.getRetentionDays() : 7;
            List<Database> runningDbs = databaseRepository.findByIdTypeDBAndStatusAndDeletedAtIsNull(
                    idTypeDB,
                    DatabaseStatus.RUNNING
            );
            log.info("Bắt đầu sao lưu định kỳ cho {} ({} database đang RUNNING)", typeDb.getName(), runningDbs.size());

            for (Database db : runningDbs) {
                backupSingleDatabase(db, engine);
            }

            List<Database> allDbs = databaseRepository.findByIdTypeDBAndDeletedAtIsNull(idTypeDB);
            for (Database db : allDbs) {
                cleanupExpiredBackups(db, retentionDays);
            }
        } catch (Exception e) {
            log.error("Lỗi không mong muốn trong đợt backup idTypeDB={}: {}", idTypeDB, e.getMessage(), e);
        } finally {
            runningTypeIds.remove(idTypeDB);
        }
    }

    // ==================== PRIVATE HELPERS ====================

    private void backupSingleDatabase(Database db, DatabaseBackupEngine engine) {
        if (db.getContainerId() == null || db.getContainerId().isBlank()) {
            return;
        }

        LocalDateTime now = LocalDateTime.now(VN_ZONE);
        BackupStorage.BackupTarget target = null;

        try {
            target = backupStorage.prepareTarget(
                    engine.getEngineKey(),
                    db.getId(),
                    db.getName(),
                    engine.getFileExtension(),
                    now
            );

            engine.dump(db.getContainerId(), target.absolutePath());

            long sizeBytes = Files.size(target.absolutePath());
            if (sizeBytes <= 0) {
                throw new IllegalStateException("File sao lưu rỗng (0 byte)");
            }
            float sizeMb = (float) (sizeBytes / (1024.0 * 1024.0));

            backupRepository.save(Backup.builder()
                    .idDB(db.getId())
                    .fileName(target.fileName())
                    .filePath(target.relativePath())
                    .fileSizeMb(sizeMb)
                    .status(BackupStatus.SUCCESS)
                    .createdAt(now)
                    .build());

            String msg = String.format(
                    "Sao lưu tự động thành công database %s (%s - %.2f MB)",
                    db.getName(), target.fileName(), sizeMb
            );
            activityLogService.logTargetDb(db.getIdUser(), db.getId(), ActionType.BACKUP_DB, msg);
            notifyOwner(db.getIdUser(), db.getId(), msg);

            if (mailOnSuccess) {
                sendBackupMail(db, "[CloudDB] Sao lưu thành công database " + db.getName(), "THÀNH CÔNG", msg, now);
            }
            log.info("Backup SUCCESS dbId={} ({}) -> {}", db.getId(), db.getName(), target.relativePath());
        } catch (Exception e) {
            log.error("Backup FAILED dbId={} ({}): {}", db.getId(), db.getName(), e.getMessage(), e);
            if (target != null) {
                backupStorage.deleteFileIfExists(target.relativePath());
            }

            String failedName = target != null ? target.fileName() : db.getName() + "_failed" + engine.getFileExtension();
            backupRepository.save(Backup.builder()
                    .idDB(db.getId())
                    .fileName(failedName)
                    .filePath("")
                    .fileSizeMb(0f)
                    .status(BackupStatus.FAILED)
                    .createdAt(now)
                    .build());

            String errMsg = String.format("Sao lưu tự động thất bại cho database %s: %s", db.getName(), e.getMessage());
            activityLogService.logTargetDb(db.getIdUser(), db.getId(), ActionType.BACKUP_DB, errMsg);
            notifyOwner(db.getIdUser(), db.getId(), errMsg);
            sendBackupMail(db, "[CloudDB] Cảnh báo: Sao lưu thất bại database " + db.getName(), "THẤT BẠI", errMsg, now);
        }
    }

    private void cleanupExpiredBackups(Database db, int retentionDays) {
        LocalDateTime cutoff = LocalDateTime.now(VN_ZONE).minusDays(retentionDays);
        List<Backup> expiredList = backupRepository.findByIdDBAndCreatedAtBefore(db.getId(), cutoff);
        if (expiredList.isEmpty()) {
            return;
        }

        for (Backup backup : expiredList) {
            backupStorage.deleteFileIfExists(backup.getFilePath());
            backupRepository.delete(backup);
        }

        String msg = String.format(
                "Hệ thống tự động xóa %d bản sao lưu quá hạn (%d ngày) của database %s",
                expiredList.size(), retentionDays, db.getName()
        );
        activityLogService.logTargetDb(db.getIdUser(), db.getId(), ActionType.BACKUP_DB, msg);
        notifyOwner(db.getIdUser(), db.getId(), msg);

        if (mailOnCleanup) {
            sendBackupMail(
                    db,
                    "[CloudDB] Đã dọn bản sao lưu quá hạn - " + db.getName(),
                    "DỌN DẸP",
                    msg,
                    LocalDateTime.now(VN_ZONE)
            );
        }
        log.info("Cleanup retention dbId={}: đã xóa {} bản cũ hơn {} ngày", db.getId(), expiredList.size(), retentionDays);
    }

    private DatabaseBackupEngine findEngine(String dbTypeName) {
        return backupEngines.stream()
                .filter(engine -> engine.supports(dbTypeName))
                .findFirst()
                .orElse(null);
    }

    private DatabaseBackupEngine resolveEngineOrThrow(String dbTypeName) {
        DatabaseBackupEngine engine = findEngine(dbTypeName);
        if (engine == null) {
            throw new BusinessException(
                    "Chưa hỗ trợ sao lưu/phục hồi cho loại database: " + dbTypeName,
                    HttpStatus.BAD_REQUEST
            );
        }
        return engine;
    }

    private AuthContext authorize(String username, Integer databaseId) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException("Không tìm thấy người dùng: " + username, HttpStatus.NOT_FOUND));

        Database db = databaseRepository.findByIdAndDeletedAtIsNull(databaseId)
                .orElseThrow(() -> new BusinessException("Không tìm thấy database id=" + databaseId, HttpStatus.NOT_FOUND));

        boolean isOwner = db.getIdUser().equals(user.getId());
        boolean isAdmin = user.getRole() == Role.ADMIN;
        if (!isOwner && !isAdmin) {
            throw new BusinessException("Bạn không có quyền truy cập bản sao lưu của database này", HttpStatus.FORBIDDEN);
        }
        return new AuthContext(user, db);
    }

    private Backup getValidSuccessBackup(Integer databaseId, Integer backupId) {
        Backup backup = backupRepository.findById(backupId)
                .orElseThrow(() -> new BusinessException("Không tìm thấy bản sao lưu id=" + backupId, HttpStatus.NOT_FOUND));

        if (!backup.getIdDB().equals(databaseId)) {
            throw new BusinessException("Bản sao lưu không thuộc database này", HttpStatus.BAD_REQUEST);
        }
        if (backup.getStatus() != BackupStatus.SUCCESS) {
            throw new BusinessException("Chỉ có thể thao tác trên bản sao lưu có trạng thái thành công", HttpStatus.BAD_REQUEST);
        }
        return backup;
    }

    private Path resolveExistingBackupFile(Backup backup) {
        Path filePath = backupStorage.resolveRelativePath(backup.getFilePath());
        if (filePath == null || !Files.exists(filePath) || !Files.isRegularFile(filePath)) {
            throw new BusinessException("File sao lưu không còn tồn tại trên máy chủ", HttpStatus.NOT_FOUND);
        }
        return filePath;
    }

    private void notifyOwner(Integer userId, Integer databaseId, String message) {
        try {
            notificationService.sendNotification(
                    userId,
                    databaseId,
                    message,
                    NotificationType.Database,
                    "/databases/" + databaseId
            );
        } catch (Exception e) {
            log.warn("Không thể gửi thông báo backup cho userId={}: {}", userId, e.getMessage());
        }
    }

    private void sendBackupMail(
            Database db,
            String subject,
            String statusLabel,
            String message,
            LocalDateTime time
    ) {
        try {
            User owner = userRepository.findById(db.getIdUser()).orElse(null);
            if (owner == null || owner.getEmail() == null || owner.getEmail().isBlank()) {
                return;
            }
            Map<String, Object> vars = new HashMap<>();
            vars.put("recipientName", owner.getFullname() != null && !owner.getFullname().isBlank()
                    ? owner.getFullname()
                    : owner.getUsername());
            vars.put("databaseName", db.getName());
            vars.put("statusLabel", statusLabel);
            vars.put("message", message);
            vars.put("time", time.format(DISPLAY_FMT));

            mailService.sendHtmlMail(owner.getEmail(), subject, "backup-notification", vars);
        } catch (Exception e) {
            log.warn("Không thể gửi email backup cho userId={}: {}", db.getIdUser(), e.getMessage());
        }
    }

    private record AuthContext(User user, Database db) {}
}
package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.core.response.PaginationResponse;
import com.example.clouddbbe.core.security.CryptoUtil;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.database.dto.AdminDatabaseResponse;
import com.example.clouddbbe.module.database.dto.AdminDatabaseSummaryResponse;
import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.database.dto.DeleteDatabaseOtpResponse;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.AdminDatabaseProjection;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.database.service.provisioner.DatabaseProvisioner;
import com.example.clouddbbe.module.dbconfig.entity.OptionDatabase;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.entity.Version;
import com.example.clouddbbe.module.dbconfig.repository.OptionDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.VersionRepository;
import com.example.clouddbbe.module.mail.service.MailService;
import com.example.clouddbbe.module.user.entity.Role;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class DatabaseServiceImpl implements DatabaseService {

    private final DatabaseRepository databaseRepository;
    private final UserRepository userRepository;
    private final TypeDatabaseRepository typeDatabaseRepository;
    private final VersionRepository versionRepository;
    private final OptionDatabaseRepository optionDatabaseRepository;

    private final PortAllocatorService portAllocatorService;
    private final ActivityLogService activityLogService;
    private final DatabaseDeleteOtpStore databaseDeleteOtpStore;
    private final MailService mailService;
    private final CryptoUtil cryptoUtil;
    private final DockerClient dockerClient;
    private final List<DatabaseProvisioner> provisioners;

    @Value("${app.docker.public-host}")
    private String publicHost;

    @Override
    public DatabaseResponse createDatabase(String currentUsername, CreateDatabaseRequest request) {
        User user = getActiveUser(currentUsername);

        if (databaseRepository.existsByIdUserAndNameAndDeletedAtIsNullAndStatusNot(
                user.getId(), request.name(), DatabaseStatus.FAILED)) {
            throw new BusinessException("Bạn đã có database trùng tên: " + request.name(), HttpStatus.CONFLICT);
        }

        TypeDatabase typeDb = typeDatabaseRepository.findById(request.idTypeDB())
                .filter(t -> Boolean.TRUE.equals(t.getIsActive()))
                .orElseThrow(() -> new BusinessException("Loại database không tồn tại hoặc đang bị tắt", HttpStatus.BAD_REQUEST));

        DatabaseProvisioner provisioner = provisioners.stream()
                .filter(p -> p.supports(typeDb.getName()))
                .findFirst()
                .orElseThrow(() -> new BusinessException(
                        "Chưa hỗ trợ khởi tạo loại database: " + typeDb.getName(), HttpStatus.BAD_REQUEST));

        Version version = versionRepository.findById(request.idVersion())
                .filter(v -> Boolean.TRUE.equals(v.getIsActive())
                        && v.getTypeDatabase().getId().equals(typeDb.getId()))
                .orElseThrow(() -> new BusinessException("Phiên bản database không hợp lệ hoặc đang bị tắt", HttpStatus.BAD_REQUEST));

        OptionDatabase option = optionDatabaseRepository.findById(request.idOption())
                .filter(o -> Boolean.TRUE.equals(o.getIsActive())
                        && o.getTypeDatabase().getId().equals(typeDb.getId()))
                .orElseThrow(() -> new BusinessException("Gói cấu hình không hợp lệ hoặc đang bị tắt", HttpStatus.BAD_REQUEST));

        // 1. Pre-flight check: Docker phải sống và image phải hợp lệ
        provisioner.checkDockerConnection();
        String imageName = provisioner.ensureImagePresent(version.getVersionDatabase());

        // 2. Cấp port, tạo & start container ngay trên luồng chính
        int allocatedPort = portAllocatorService.reserveAvailablePort();
        String rawPassword = cryptoUtil.generateRandomPassword(16);
        String containerName = buildContainerName(user.getUsername(), request.name());

        DatabaseProvisioner.StartedContainer startedContainer = null;
        Database savedDb;

        try {
            startedContainer = provisioner.createAndStartContainer(
                    imageName,
                    containerName,
                    rawPassword,
                    allocatedPort,
                    typeDb.getPort(),
                    option.getCpu(),
                    option.getRam()
            );

            Database db = Database.builder()
                    .idTypeDB(typeDb.getId())
                    .version(version.getVersionDatabase())
                    .idUser(user.getId())
                    .name(request.name())
                    .username(provisioner.getDefaultUsername())
                    .password(cryptoUtil.encrypt(rawPassword))
                    .containerId(startedContainer.containerId())
                    .host(publicHost)
                    .portContainer(allocatedPort)
                    .cpu(option.getCpu())
                    .ram(option.getRam())
                    .storage(option.getStorage())
                    .usedStorage(0.0f)
                    .status(DatabaseStatus.CREATING)
                    .build();

            savedDb = databaseRepository.save(db);
        } catch (Exception e) {
            if (startedContainer != null) {
                provisioner.rollbackResources(startedContainer.containerId(), startedContainer.volumeName());
            }
            throw e;
        } finally {
            portAllocatorService.releaseInFlightPort(allocatedPort);
        }

        // 3. Đẩy phần chờ DB sẵn sàng + tạo user/phân quyền sang luồng nền Async
        provisioner.waitAndConfigureAsync(
                savedDb.getId(),
                startedContainer.containerId(),
                startedContainer.volumeName(),
                rawPassword
        );

        return mapToResponse(savedDb, true);
    }

    @Override
    @Transactional
    public DatabaseResponse stopDatabase(String currentUsername, Integer databaseId) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);
        ensureControllableContainer(db);

        if (db.getStatus() != DatabaseStatus.RUNNING) {
            throw new BusinessException("Chỉ có thể dừng database đang ở trạng thái RUNNING", HttpStatus.BAD_REQUEST);
        }

        dockerClient.stopContainerCmd(db.getContainerId()).withTimeout(15).exec();

        db.setStatus(DatabaseStatus.STOPPED);
        Database updated = databaseRepository.save(db);

        activityLogService.logTargetDb(
                user.getId(),
                db.getId(),
                ActionType.STOP_DB,
                "Đã dừng database " + db.getName()
        );

        return mapToResponse(updated, false);
    }

    @Override
    @Transactional
    public DatabaseResponse startDatabase(String currentUsername, Integer databaseId) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);
        ensureControllableContainer(db);

        if (db.getStatus() != DatabaseStatus.STOPPED) {
            throw new BusinessException("Chỉ có thể tiếp tục (start) database đang ở trạng thái STOPPED", HttpStatus.BAD_REQUEST);
        }

        dockerClient.startContainerCmd(db.getContainerId()).exec();

        db.setStatus(DatabaseStatus.RUNNING);
        Database updated = databaseRepository.save(db);

        activityLogService.logTargetDb(
                user.getId(),
                db.getId(),
                ActionType.START_DB,
                "Đã khởi động lại (continue) database " + db.getName()
        );

        return mapToResponse(updated, false);
    }

    @Override
    @Transactional
    public DatabaseResponse restartDatabase(String currentUsername, Integer databaseId) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);
        ensureControllableContainer(db);

        dockerClient.restartContainerCmd(db.getContainerId()).withTimeout(15).exec();

        db.setStatus(DatabaseStatus.RUNNING);
        Database updated = databaseRepository.save(db);

        activityLogService.logTargetDb(
                user.getId(),
                db.getId(),
                ActionType.RESTART_DB,
                "Đã restart database " + db.getName()
        );

        return mapToResponse(updated, false);
    }

    @Override
    public DeleteDatabaseOtpResponse requestDeleteOtp(String currentUsername, Integer databaseId) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);

        if (db.getStatus() == DatabaseStatus.CREATING) {
            throw new BusinessException(
                    "Database đang trong quá trình khởi tạo, vui lòng chờ hoàn tất trước khi xóa",
                    HttpStatus.CONFLICT
            );
        }

        if (db.getStatus() == DatabaseStatus.FAILED) {
            return new DeleteDatabaseOtpResponse(
                    false,
                    maskEmail(user.getEmail()),
                    0,
                    0L,
                    "Database ở trạng thái FAILED, không cần xác nhận OTP để dọn dẹp."
            );
        }

        if (user.getEmail() == null || user.getEmail().isBlank()) {
            throw new BusinessException(
                    "Tài khoản chưa có email để nhận mã OTP xác nhận xóa database",
                    HttpStatus.BAD_REQUEST
            );
        }

        databaseDeleteOtpStore.checkResendCooldown(user.getId(), db.getId());
        String otp = databaseDeleteOtpStore.generateAndSave(user.getId(), db.getId());

        String displayName = (user.getFullname() != null && !user.getFullname().isBlank())
                ? user.getFullname()
                : user.getUsername();

        String engineInfo = typeDatabaseRepository.findById(db.getIdTypeDB())
                .map(t -> t.getName() + " " + db.getVersion())
                .orElse(db.getVersion());

        mailService.sendHtmlMail(
                user.getEmail(),
                "[CloudDB] Mã OTP xác nhận xóa database " + db.getName(),
                "delete-database-otp",
                Map.of(
                        "displayName", displayName,
                        "databaseName", db.getName(),
                        "engineInfo", engineInfo,
                        "otpCode", otp,
                        "expirationMinutes", databaseDeleteOtpStore.getExpirationMinutes()
                )
        );

        return new DeleteDatabaseOtpResponse(
                true,
                maskEmail(user.getEmail()),
                databaseDeleteOtpStore.getExpirationMinutes(),
                databaseDeleteOtpStore.getResendCooldownSeconds(),
                "Đã gửi mã OTP xác nhận tới email của bạn."
        );
    }

    @Override
    @Transactional
    public void deleteDatabase(String currentUsername, Integer databaseId) {
        deleteDatabase(currentUsername, databaseId, null);
    }

    @Override
    @Transactional
    public void deleteDatabase(String currentUsername, Integer databaseId, String otp) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);

        if (db.getStatus() == DatabaseStatus.CREATING) {
            throw new BusinessException(
                    "Database đang trong quá trình khởi tạo, vui lòng chờ hoàn tất trước khi xóa",
                    HttpStatus.CONFLICT
            );
        }

        if (db.getStatus() != DatabaseStatus.FAILED) {
            databaseDeleteOtpStore.verifyAndConsume(user.getId(), db.getId(), otp);
        }

        // Gỡ Docker container và Named Volume (bỏ qua nếu DB ở trạng thái FAILED và đã rollback)
        if (db.getContainerId() != null && !db.getContainerId().isBlank()) {
            removeContainerAndVolumes(db.getContainerId());
        }

        // Xóa mềm bản ghi (tự động giải phóng port vì findAllActivePorts lọc deletedAt IS NULL)
        if (db.getStatus() == DatabaseStatus.RUNNING) {
            db.setStatus(DatabaseStatus.STOPPED);
        }
        db.setContainerId(null);
        db.setDeletedAt(LocalDateTime.now());
        databaseRepository.save(db);

        activityLogService.logTargetDb(
                user.getId(),
                db.getId(),
                ActionType.DELETE_DB,
                "Đã xóa database " + db.getName()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DatabaseResponse getDatabaseDetail(String currentUsername, Integer databaseId) {
        User user = getActiveUser(currentUsername);
        Database db = getAuthorizedDatabase(user, databaseId);
        return mapToResponse(db, true);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DatabaseResponse> getMyDatabases(String currentUsername) {
        User user = getActiveUser(currentUsername);
        return databaseRepository.findByIdUserAndDeletedAtIsNullOrderByCreatedAtDesc(user.getId())
                .stream()
                .map(db -> mapToResponse(db, false))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponse<AdminDatabaseResponse> getAllDatabasesForAdmin(
            String keyword,
            DatabaseStatus status,
            Integer idTypeDB,
            int page,
            int size,
            String sortBy,
            String sortDir
    ) {
        String safeKeyword = (keyword != null && !keyword.isBlank()) ? keyword.trim() : null;
        String safeStatus = (status != null) ? status.name() : null;

        String validSortBy = switch (sortBy == null ? "" : sortBy) {
            case "cpuUsage", "ramUsage", "storageUsage", "createdAt" -> sortBy;
            default -> "createdAt";
        };
        String validSortDir = "asc".equalsIgnoreCase(sortDir) ? "asc" : "desc";

        Page<AdminDatabaseResponse> resultPage = databaseRepository
                .findAllForAdmin(
                        safeKeyword,
                        safeStatus,
                        idTypeDB,
                        validSortBy,
                        validSortDir,
                        PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100))
                )
                .map(this::mapToAdminResponse);

        return PaginationResponse.of(resultPage);
    }

    @Override
    @Transactional(readOnly = true)
    public AdminDatabaseSummaryResponse getAdminDatabaseSummary() {
        return AdminDatabaseSummaryResponse.builder()
                .total(databaseRepository.countByDeletedAtIsNull())
                .running(databaseRepository.countByStatusAndDeletedAtIsNull(DatabaseStatus.RUNNING))
                .stopped(databaseRepository.countByStatusAndDeletedAtIsNull(DatabaseStatus.STOPPED))
                .creating(databaseRepository.countByStatusAndDeletedAtIsNull(DatabaseStatus.CREATING))
                .failed(databaseRepository.countByStatusAndDeletedAtIsNull(DatabaseStatus.FAILED))
                .build();
    }

    // ==================== HELPER METHODS ====================

    private User getActiveUser(String username) {
        return userRepository.findByUsername(username)
                .orElseThrow(() -> new BusinessException("Không tìm thấy người dùng: " + username, HttpStatus.NOT_FOUND));
    }

    private Database getAuthorizedDatabase(User user, Integer databaseId) {
        Database db = databaseRepository.findByIdAndDeletedAtIsNull(databaseId)
                .orElseThrow(() -> new BusinessException("Không tìm thấy database id=" + databaseId, HttpStatus.NOT_FOUND));

        boolean isOwner = db.getIdUser().equals(user.getId());
        boolean isAdmin = user.getRole() == Role.ADMIN;
        if (!isOwner && !isAdmin) {
            throw new BusinessException("Bạn không có quyền thao tác trên database này", HttpStatus.FORBIDDEN);
        }
        return db;
    }

    private void ensureControllableContainer(Database db) {
        if (db.getStatus() == DatabaseStatus.CREATING) {
            throw new BusinessException("Database đang trong quá trình khởi tạo, vui lòng chờ", HttpStatus.CONFLICT);
        }
        if (db.getStatus() == DatabaseStatus.FAILED || db.getContainerId() == null) {
            throw new BusinessException("Database khởi tạo lỗi hoặc không có container hợp lệ", HttpStatus.BAD_REQUEST);
        }
    }

    private String maskEmail(String email) {
        if (email == null || !email.contains("@")) {
            return "";
        }
        String[] parts = email.split("@", 2);
        String local = parts[0];
        String prefix = local.length() <= 2 ? local.substring(0, 1) : local.substring(0, 2);
        return prefix + "***@" + parts[1];
    }

    private void removeContainerAndVolumes(String containerId) {
        List<String> namedVolumes = new ArrayList<>();

        // 1. Inspect container trước khi xóa để lấy chính xác tên Named Volume (vol_<containerName>)
        try {
            InspectContainerResponse inspect = dockerClient.inspectContainerCmd(containerId).exec();
            if (inspect.getMounts() != null) {
                for (InspectContainerResponse.Mount mount : inspect.getMounts()) {
                    if (mount.getName() != null && !mount.getName().isBlank()) {
                        namedVolumes.add(mount.getName());
                    }
                }
            }
        } catch (NotFoundException e) {
            // Container đã bị xóa thủ công trước đó -> vẫn tiếp tục xóa mềm trong DB để tránh kẹt bản ghi
            log.warn("Container {} không còn tồn tại trên Docker Engine, bỏ qua bước gỡ container", containerId);
            return;
        } catch (Exception e) {
            log.error("Không thể kiểm tra container {} trên Docker Engine: {}", containerId, e.getMessage());
            throw new BusinessException(
                    "Không thể kết nối tới Docker Engine để xóa container. Vui lòng thử lại sau.",
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }

        // 2. Xóa ép container trước để giải phóng lock trên volume
        try {
            dockerClient.removeContainerCmd(containerId)
                    .withForce(true)
                    .withRemoveVolumes(true)
                    .exec();
            log.info("Đã xóa Docker container: {}", containerId);
        } catch (NotFoundException e) {
            log.warn("Container {} đã biến mất trước khi gọi remove", containerId);
        } catch (Exception e) {
            log.error("Lỗi khi xóa container {}: {}", containerId, e.getMessage(), e);
            throw new BusinessException(
                    "Không thể xóa Docker container: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR
            );
        }

        // 3. Xóa các Named Volume gắn với container (removeVolumes(true) ở trên chỉ xóa anonymous volume)
        for (String volumeName : namedVolumes) {
            try {
                dockerClient.removeVolumeCmd(volumeName).exec();
                log.info("Đã xóa Docker Named Volume: {}", volumeName);
            } catch (NotFoundException e) {
                log.warn("Volume {} không còn tồn tại, bỏ qua", volumeName);
            } catch (Exception e) {
                // Container đã xóa xong nên chỉ log cảnh báo, không rollback transaction DB
                log.error("Không thể xóa Docker volume {}: {}", volumeName, e.getMessage());
            }
        }
    }

    private String buildContainerName(String username, String dbName) {
        String safeUser = username.toLowerCase().replaceAll("[^a-z0-9_-]", "");
        String safeDb = dbName.toLowerCase().replaceAll("[^a-z0-9_-]", "");
        String hash = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        return safeUser + "_" + safeDb + "_" + hash;
    }

    private DatabaseResponse mapToResponse(Database db, boolean includeDecryptedPassword) {
        return DatabaseResponse.builder()
                .id(db.getId())
                .idTypeDB(db.getIdTypeDB())
                .version(db.getVersion())
                .idUser(db.getIdUser())
                .name(db.getName())
                .username(db.getUsername())
                .password(includeDecryptedPassword ? cryptoUtil.decrypt(db.getPassword()) : null)
                .containerId(db.getContainerId())
                .host(db.getHost())
                .portContainer(db.getPortContainer())
                .cpu(db.getCpu())
                .ram(db.getRam())
                .usedStorage(db.getUsedStorage())
                .storage(db.getStorage())
                .status(db.getStatus())
                .createdAt(db.getCreatedAt())
                .build();
    }

    private AdminDatabaseResponse mapToAdminResponse(AdminDatabaseProjection p) {
        DatabaseStatus status = DatabaseStatus.valueOf(p.getStatus());
        boolean isStoppedOrFailed = status == DatabaseStatus.STOPPED || status == DatabaseStatus.FAILED;

        Float cpuUsage = isStoppedOrFailed ? Float.valueOf(0f) : p.getCpuUsage();
        Float ramUsage = isStoppedOrFailed ? Float.valueOf(0f) : p.getRamUsage();

        Float storagePercent = null;
        if (p.getStorageLimit() != null && p.getStorageLimit() > 0) {
            float used = p.getUsedStorage() != null ? p.getUsedStorage() : 0f;
            storagePercent = Math.round((used / p.getStorageLimit()) * 1000f) / 10f;
        }

        return AdminDatabaseResponse.builder()
                .id(p.getId())
                .name(p.getName())
                .idTypeDB(p.getIdTypeDB())
                .engineName(p.getEngineName())
                .version(p.getVersion())
                .idUser(p.getIdUser())
                .ownerUsername(p.getOwnerUsername())
                .ownerFullname(p.getOwnerFullname())
                .ownerEmail(p.getOwnerEmail())
                .status(status)
                .cpuLimit(p.getCpuLimit())
                .ramLimit(p.getRamLimit())
                .storageLimit(p.getStorageLimit())
                .usedStorage(p.getUsedStorage())
                .cpuUsage(cpuUsage)
                .ramUsage(ramUsage)
                .storageUsagePercent(storagePercent)
                .metricsUpdatedAt(p.getMetricsUpdatedAt())
                .createdAt(p.getCreatedAt())
                .build();
    }
}
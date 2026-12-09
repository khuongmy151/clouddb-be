package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.core.security.CryptoUtil;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.database.service.provisioner.DatabaseProvisioner;
import com.example.clouddbbe.module.dbconfig.entity.OptionDatabase;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.entity.Version;
import com.example.clouddbbe.module.dbconfig.repository.OptionDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.VersionRepository;
import com.example.clouddbbe.module.user.entity.Role;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import com.github.dockerjava.api.DockerClient;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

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
                provisioner.rollbackResources(startedContainer.containerId(), startedContainer.hostVolumePath());
            }
            throw e;
        } finally {
            portAllocatorService.releaseInFlightPort(allocatedPort);
        }

        // 3. Đẩy phần chờ DB sẵn sàng + tạo user/phân quyền sang luồng nền Async
        provisioner.waitAndConfigureAsync(
                savedDb.getId(),
                startedContainer.containerId(),
                startedContainer.hostVolumePath(),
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
}
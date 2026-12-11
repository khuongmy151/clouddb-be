package com.example.clouddbbe.module.database.service.provisioner;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.model.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;

@Slf4j
@Service
public class MongoDockerProvisioner extends AbstractDockerProvisioner {

    private final DatabaseRepository databaseRepository;
    private final ActivityLogService activityLogService;

    @Value("${app.mongo.root-username:mongoroot}")
    private String mongoRootUsername;

    @Value("${app.mongo.root-password}")
    private String mongoRootPassword;

    @Value("${app.mongo.default-user:mongoadmin}")
    private String mongoDefaultUser;

    @Value("${app.mongo.ready-timeout-seconds:120}")
    private int readyTimeoutSeconds;

    public MongoDockerProvisioner(
            DockerClient dockerClient,
            DatabaseRepository databaseRepository,
            ActivityLogService activityLogService
    ) {
        super(dockerClient);
        this.databaseRepository = databaseRepository;
        this.activityLogService = activityLogService;
    }

    @Override
    public boolean supports(String dbTypeName) {
        if (dbTypeName == null) return false;
        String normalized = dbTypeName.trim().toLowerCase().replaceAll("\\s+", "");
        return normalized.equals("mongo") || normalized.equals("mongodb");
    }

    @Override
    protected String getImageRepository() {
        return "mongo";
    }

    @Override
    public String getDefaultUsername() {
        return mongoDefaultUser;
    }

    @Override
    public StartedContainer createAndStartContainer(
            String imageName,
            String containerName,
            String rawPassword,
            int hostPort,
            int internalPort,
            float cpu,
            float ramGb
    ) {
        String containerId = null;
        String volumeName = null;
        try {
            volumeName = createNamedVolume(containerName);

            ExposedPort containerPort = ExposedPort.tcp(internalPort);
            Ports portBindings = new Ports();
            portBindings.bind(containerPort, Ports.Binding.bindPort(hostPort));

            long memoryBytes = Math.round(ramGb * 1024.0) * 1024L * 1024L;
            long nanoCpus = Math.round(cpu * 1_000_000_000.0);

            HostConfig hostConfig = HostConfig.newHostConfig()
                    .withRestartPolicy(RestartPolicy.unlessStoppedRestart())
                    .withPortBindings(portBindings)
                    .withBinds(new Bind(volumeName, new Volume("/data/db")))
                    .withNanoCPUs(nanoCpus)
                    .withMemory(memoryBytes);

            CreateContainerResponse container = dockerClient.createContainerCmd(imageName)
                    .withName(containerName)
                    .withHostConfig(hostConfig)
                    .withExposedPorts(containerPort)
                    .withEnv(
                            "MONGO_INITDB_ROOT_USERNAME=" + mongoRootUsername,
                            "MONGO_INITDB_ROOT_PASSWORD=" + mongoRootPassword
                    )
                    .exec();

            containerId = container.getId();
            dockerClient.startContainerCmd(containerId).exec();

            return new StartedContainer(containerId, volumeName);
        } catch (Exception e) {
            log.error("Lỗi tạo/khởi chạy MongoDB container {}: {}", containerName, e.getMessage(), e);
            rollbackResources(containerId, volumeName);
            throw new BusinessException(
                    "Không thể khởi tạo Docker container MongoDB: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    @Override
    @Async("dockerTaskExecutor")
    public void waitAndConfigureAsync(Integer dbId, String containerId, String volumeName, String rawPassword) {
        Database db = databaseRepository.findById(dbId).orElse(null);
        if (db == null) {
            rollbackResources(containerId, volumeName);
            return;
        }

        try {
            waitForMongoReady(containerId, readyTimeoutSeconds);
            createUserAndInitDefaultDb(containerId, rawPassword);

            db.setStatus(DatabaseStatus.RUNNING);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo thành công MongoDB " + db.getVersion() + " (" + db.getName() + ") trên port " + db.getPortContainer()
            );
            log.info("Hoàn tất cấu hình MongoDB container id={} cho dbId={}", containerId, dbId);
        } catch (Exception e) {
            log.error("Lỗi ở bước chờ/phân quyền MongoDB (dbId={}): {}", dbId, e.getMessage(), e);
            rollbackResources(containerId, volumeName);

            db.setStatus(DatabaseStatus.FAILED);
            db.setContainerId(null);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo MongoDB thất bại (" + db.getName() + "): " + e.getMessage()
            );
        }
    }

    private void waitForMongoReady(String containerId, int timeoutSeconds) throws Exception {
        long startTime = System.currentTimeMillis();
        long deadline = startTime + timeoutSeconds * 1000L;
        int attempt = 0;

        while (System.currentTimeMillis() < deadline) {
            attempt++;
            assertContainerRunning(containerId, "MongoDB");

            // Kết nối TCP 127.0.0.1:27017 kèm auth để chắc chắn MongoDB đã qua bước init tạm thời
            ExecResult check = execMongoEval(containerId, "db.adminCommand({ ping: 1 }).ok");
            if (check.exitCode() == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("MongoDB container {} đã sẵn sàng sau {}s", containerId, elapsed);
                return;
            }

            if (attempt % 5 == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("Đang chờ MongoDB container {} khởi tạo... ({}s/{}s)", containerId, elapsed, timeoutSeconds);
            }
            Thread.sleep(2000);
        }
        throw new IllegalStateException("Quá thời gian chờ MongoDB sẵn sàng (" + timeoutSeconds + "s)");
    }

    private void createUserAndInitDefaultDb(String containerId, String rawPassword) throws Exception {
        String safeUser = escapeJsString(mongoDefaultUser);
        String escapedPassword = escapeJsString(rawPassword);

        // Phương án B: tạo user trong admin (authSource=admin), cấp readWriteAnyDatabase + dbAdminAnyDatabase
        // Đồng thời tạo trước collection 'welcome' trong defaultdb để hiển thị sẵn trên Compass/DBeaver
        String js = String.format("""
                const adminDb = db.getSiblingDB('admin');
                adminDb.createUser({
                  user: '%1$s',
                  pwd: '%2$s',
                  roles: [
                    { role: 'readWriteAnyDatabase', db: 'admin' },
                    { role: 'dbAdminAnyDatabase', db: 'admin' }
                  ]
                });
                const defaultDb = db.getSiblingDB('defaultdb');
                defaultDb.createCollection('welcome');
                """, safeUser, escapedPassword);

        ExecResult result = execMongoEval(containerId, js);
        if (result.exitCode() != 0) {
            throw new IllegalStateException("Tạo user & phân quyền MongoDB thất bại: " + result.stderr() + " " + result.stdout());
        }
    }

    /**
     * Tự động nhận diện mongosh (MongoDB 6.0+) hoặc mongo (5.0 trở xuống).
     * Truyền thông tin đăng nhập và script qua biến môi trường để tránh lỗi ký tự đặc biệt trong shell.
     */
    private ExecResult execMongoEval(String containerId, String jsScript) throws InterruptedException {
        String script = """
                if command -v mongosh >/dev/null 2>&1; then
                  mongosh --quiet --host 127.0.0.1 --port 27017 -u "$MONGO_ROOT_USER" -p "$MONGO_ROOT_PASS" --authenticationDatabase admin --eval "$MONGO_JS"
                else
                  mongo --quiet --host 127.0.0.1 --port 27017 -u "$MONGO_ROOT_USER" -p "$MONGO_ROOT_PASS" --authenticationDatabase admin --eval "$MONGO_JS"
                fi
                """;

        return execCommand(
                containerId,
                List.of(
                        "MONGO_ROOT_USER=" + mongoRootUsername,
                        "MONGO_ROOT_PASS=" + mongoRootPassword,
                        "MONGO_JS=" + jsScript
                ),
                "sh", "-c", script
        );
    }

    private String escapeJsString(String input) {
        return input.replace("\\", "\\\\").replace("'", "\\'");
    }
}
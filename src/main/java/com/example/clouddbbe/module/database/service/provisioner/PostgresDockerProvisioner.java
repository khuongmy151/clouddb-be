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

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

@Slf4j
@Service
public class PostgresDockerProvisioner extends AbstractDockerProvisioner {

    private final DatabaseRepository databaseRepository;
    private final ActivityLogService activityLogService;

    @Value("${app.docker.volume-base-path}")
    private String volumeBasePath;

    @Value("${app.postgres.root-password}")
    private String postgresRootPassword;

    @Value("${app.postgres.default-user}")
    private String postgresDefaultUser;

    @Value("${app.postgres.ready-timeout-seconds:180}")
    private int readyTimeoutSeconds;

    public PostgresDockerProvisioner(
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
        String normalized = dbTypeName.trim().toLowerCase();
        return normalized.equals("postgres") || normalized.equals("postgresql");
    }

    @Override
    protected String getImageRepository() {
        return "postgres";
    }

    @Override
    public String getDefaultUsername() {
        return postgresDefaultUser;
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
        Path hostVolumePath = null;
        try {
            hostVolumePath = Paths.get(volumeBasePath, containerName).toAbsolutePath();
            Files.createDirectories(hostVolumePath);

            ExposedPort containerPort = ExposedPort.tcp(internalPort);
            Ports portBindings = new Ports();
            portBindings.bind(containerPort, Ports.Binding.bindPort(hostPort));

            long memoryBytes = Math.round(ramGb * 1024.0) * 1024L * 1024L;
            long nanoCpus = Math.round(cpu * 1_000_000_000.0);

            HostConfig hostConfig = HostConfig.newHostConfig()
                    .withRestartPolicy(RestartPolicy.unlessStoppedRestart())
                    .withPortBindings(portBindings)
                    .withBinds(new Bind(hostVolumePath.toString(), new Volume("/var/lib/postgresql/data")))
                    .withNanoCPUs(nanoCpus)
                    .withMemory(memoryBytes);

            CreateContainerResponse container = dockerClient.createContainerCmd(imageName)
                    .withName(containerName)
                    .withHostConfig(hostConfig)
                    .withExposedPorts(containerPort)
                    .withEnv(
                            "POSTGRES_USER=postgres",
                            "POSTGRES_PASSWORD=" + postgresRootPassword,
                            "POSTGRES_DB=defaultdb",
                            "PGDATA=/var/lib/postgresql/data/pgdata"
                    )
                    .exec();

            containerId = container.getId();
            dockerClient.startContainerCmd(containerId).exec();

            return new StartedContainer(containerId, hostVolumePath);
        } catch (Exception e) {
            log.error("Lỗi tạo/khởi chạy PostgreSQL container {}: {}", containerName, e.getMessage(), e);
            rollbackResources(containerId, hostVolumePath);
            throw new BusinessException(
                    "Không thể khởi tạo Docker container PostgreSQL: " + e.getMessage(),
                    HttpStatus.INTERNAL_SERVER_ERROR
            );
        }
    }

    @Override
    @Async("dockerTaskExecutor")
    public void waitAndConfigureAsync(Integer dbId, String containerId, Path hostVolumePath, String rawPassword) {
        Database db = databaseRepository.findById(dbId).orElse(null);
        if (db == null) {
            rollbackResources(containerId, hostVolumePath);
            return;
        }

        try {
            waitForPostgresReady(containerId, readyTimeoutSeconds);
            createUserAndGrantPrivileges(containerId, rawPassword);

            db.setStatus(DatabaseStatus.RUNNING);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo thành công PostgreSQL " + db.getVersion() + " (" + db.getName() + ") trên port " + db.getPortContainer()
            );
            log.info("Hoàn tất cấu hình PostgreSQL container id={} cho dbId={}", containerId, dbId);
        } catch (Exception e) {
            log.error("Lỗi ở bước chờ/phân quyền PostgreSQL (dbId={}): {}", dbId, e.getMessage(), e);
            rollbackResources(containerId, hostVolumePath);

            db.setStatus(DatabaseStatus.FAILED);
            db.setContainerId(null);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo PostgreSQL thất bại (" + db.getName() + "): " + e.getMessage()
            );
        }
    }

    private void waitForPostgresReady(String containerId, int timeoutSeconds) throws Exception {
        long startTime = System.currentTimeMillis();
        long deadline = startTime + timeoutSeconds * 1000L;
        int attempt = 0;

        while (System.currentTimeMillis() < deadline) {
            attempt++;
            assertContainerRunning(containerId, "PostgreSQL");

            // Dùng -h 127.0.0.1 để chắc chắn server TCP thật đã mở (không phải server init tạm)
            ExecResult ready = execCommand(
                    containerId,
                    List.of("PGPASSWORD=" + postgresRootPassword),
                    "pg_isready", "-h", "127.0.0.1", "-U", "postgres", "-d", "defaultdb"
            );
            if (ready.exitCode() == 0) {
                ExecResult queryCheck = execCommand(
                        containerId,
                        List.of("PGPASSWORD=" + postgresRootPassword),
                        "psql", "-h", "127.0.0.1", "-U", "postgres", "-d", "defaultdb", "-c", "SELECT 1;"
                );
                if (queryCheck.exitCode() == 0) {
                    long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                    log.info("PostgreSQL container {} đã sẵn sàng sau {}s", containerId, elapsed);
                    return;
                }
            }
            if (attempt % 5 == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("Đang chờ PostgreSQL container {} khởi tạo... ({}s/{}s)", containerId, elapsed, timeoutSeconds);
            }
            Thread.sleep(2000);
        }
        throw new IllegalStateException("Quá thời gian chờ PostgreSQL sẵn sàng (" + timeoutSeconds + "s)");
    }

    private void createUserAndGrantPrivileges(String containerId, String rawPassword) throws Exception {
        String escapedPassword = rawPassword.replace("'", "''");
        String safeUser = postgresDefaultUser.replace("\"", "\"\"");

        String sql = String.format("""
                CREATE ROLE "%1$s" WITH
                    LOGIN
                    PASSWORD '%2$s'
                    NOSUPERUSER
                    CREATEDB
                    CREATEROLE
                    INHERIT
                    NOREPLICATION
                    NOBYPASSRLS;

                ALTER DATABASE defaultdb OWNER TO "%1$s";
                ALTER SCHEMA public OWNER TO "%1$s";
                REVOKE ALL ON DATABASE defaultdb FROM PUBLIC;
                GRANT ALL PRIVILEGES ON DATABASE defaultdb TO "%1$s";
                """, safeUser, escapedPassword);

        ExecResult result = execCommand(
                containerId,
                List.of("PGPASSWORD=" + postgresRootPassword),
                "psql", "-h", "127.0.0.1", "-U", "postgres", "-d", "defaultdb", "-v", "ON_ERROR_STOP=1", "-c", sql
        );
        if (result.exitCode() != 0) {
            throw new IllegalStateException("Tạo user & phân quyền PostgreSQL thất bại: " + result.stderr());
        }
    }
}
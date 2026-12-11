package com.example.clouddbbe.module.database.service.provisioner;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.model.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class PostgresDockerProvisioner extends AbstractDockerProvisioner {

    private final DatabaseRepository databaseRepository;
    private final ActivityLogService activityLogService;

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
        return normalized.equals("postgre")
                || normalized.equals("postgres")
                || normalized.equals("postgresql");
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
                    .withBinds(new Bind(volumeName, new Volume("/var/lib/postgresql/data")))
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

            return new StartedContainer(containerId, volumeName);
        } catch (Exception e) {
            log.error("Lỗi tạo/khởi chạy PostgreSQL container {}: {}", containerName, e.getMessage(), e);
            rollbackResources(containerId, volumeName);
            throw new BusinessException(
                    "Không thể khởi tạo Docker container PostgreSQL: " + e.getMessage(),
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
            waitForPostgresReady(containerId, readyTimeoutSeconds);
            fixLegacyTimezones(containerId);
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
            rollbackResources(containerId, volumeName);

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

    private void fixLegacyTimezones(String containerId) {
        try {
            String script = """
                    for dir in /usr/share/zoneinfo /usr/local/share/postgresql/timezone; do
                      if [ -f "$dir/Asia/Ho_Chi_Minh" ] && [ ! -e "$dir/Asia/Saigon" ]; then
                        ln -sf "$dir/Asia/Ho_Chi_Minh" "$dir/Asia/Saigon"
                      fi
                    done
                    """;

            ExecCreateCmdResponse exec = dockerClient.execCreateCmd(containerId)
                    .withUser("root")
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withCmd("sh", "-c", script)
                    .exec();

            dockerClient.execStartCmd(exec.getId())
                    .exec(new ResultCallback.Adapter<Frame>() {})
                    .awaitCompletion(10, TimeUnit.SECONDS);

            log.info("Đã cấu hình tương thích timezone Asia/Saigon cho container {}", containerId);
        } catch (Exception e) {
            log.warn("Không thể tạo symlink timezone Asia/Saigon cho container {}: {}", containerId, e.getMessage());
        }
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

                GRANT CREATE ON TABLESPACE pg_default TO "%1$s";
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
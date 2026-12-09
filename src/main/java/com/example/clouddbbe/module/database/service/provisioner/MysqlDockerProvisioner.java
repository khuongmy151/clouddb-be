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
public class MysqlDockerProvisioner extends AbstractDockerProvisioner {

    private final DatabaseRepository databaseRepository;
    private final ActivityLogService activityLogService;

    @Value("${app.docker.volume-base-path}")
    private String volumeBasePath;

    @Value("${app.mysql.root-password}")
    private String mysqlRootPassword;

    @Value("${app.mysql.default-user}")
    private String mysqlDefaultUser;

    @Value("${app.mysql.ready-timeout-seconds:240}")
    private int readyTimeoutSeconds;

    public MysqlDockerProvisioner(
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
        return dbTypeName != null && "mysql".equalsIgnoreCase(dbTypeName.trim());
    }

    @Override
    protected String getImageRepository() {
        return "mysql";
    }

    @Override
    public String getDefaultUsername() {
        return mysqlDefaultUser;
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
                    .withBinds(new Bind(hostVolumePath.toString(), new Volume("/var/lib/mysql")))
                    .withNanoCPUs(nanoCpus)
                    .withMemory(memoryBytes);

            CreateContainerResponse container = dockerClient.createContainerCmd(imageName)
                    .withName(containerName)
                    .withHostConfig(hostConfig)
                    .withExposedPorts(containerPort)
                    .withEnv(
                            "MYSQL_ROOT_PASSWORD=" + mysqlRootPassword,
                            "MYSQL_USER=" + mysqlDefaultUser,
                            "MYSQL_PASSWORD=" + rawPassword,
                            "MYSQL_DATABASE=defaultdb"
                    )
                    .withCmd("--partial-revokes=ON")
                    .exec();

            containerId = container.getId();
            dockerClient.startContainerCmd(containerId).exec();

            return new StartedContainer(containerId, hostVolumePath);
        } catch (Exception e) {
            log.error("Lỗi tạo/khởi chạy MySQL container {}: {}", containerName, e.getMessage(), e);
            rollbackResources(containerId, hostVolumePath);
            throw new BusinessException(
                    "Không thể khởi tạo Docker container MySQL: " + e.getMessage(),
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
            waitForMysqlReady(containerId, readyTimeoutSeconds);
            grantUserPrivileges(containerId);

            db.setStatus(DatabaseStatus.RUNNING);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo thành công MySQL " + db.getVersion() + " (" + db.getName() + ") trên port " + db.getPortContainer()
            );
            log.info("Hoàn tất cấu hình MySQL container id={} cho dbId={}", containerId, dbId);
        } catch (Exception e) {
            log.error("Lỗi ở bước chờ/phân quyền MySQL (dbId={}): {}", dbId, e.getMessage(), e);
            rollbackResources(containerId, hostVolumePath);

            db.setStatus(DatabaseStatus.FAILED);
            db.setContainerId(null);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo MySQL thất bại (" + db.getName() + "): " + e.getMessage()
            );
        }
    }

    private void waitForMysqlReady(String containerId, int timeoutSeconds) throws Exception {
        long startTime = System.currentTimeMillis();
        long deadline = startTime + timeoutSeconds * 1000L;
        int attempt = 0;

        while (System.currentTimeMillis() < deadline) {
            attempt++;
            assertContainerRunning(containerId, "MySQL");

            ExecResult ping = execCommand(
                    containerId,
                    List.of("MYSQL_PWD=" + mysqlRootPassword),
                    "mysqladmin", "ping", "-h", "127.0.0.1", "-uroot", "--silent"
            );
            if (ping.exitCode() == 0) {
                ExecResult queryCheck = execCommand(
                        containerId,
                        List.of("MYSQL_PWD=" + mysqlRootPassword),
                        "mysql", "-h", "127.0.0.1", "-uroot", "-e", "SELECT 1;"
                );
                if (queryCheck.exitCode() == 0) {
                    long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                    log.info("MySQL container {} đã sẵn sàng sau {}s", containerId, elapsed);
                    return;
                }
            }
            if (attempt % 5 == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("Đang chờ MySQL container {} khởi tạo... ({}s/{}s)", containerId, elapsed, timeoutSeconds);
            }
            Thread.sleep(2000);
        }
        throw new IllegalStateException("Quá thời gian chờ MySQL sẵn sàng (" + timeoutSeconds + "s)");
    }

    private void grantUserPrivileges(String containerId) throws Exception {
        String sql = String.format("""
                GRANT CREATE, ALTER, DROP, INSERT, UPDATE, DELETE, SELECT, REFERENCES, INDEX,
                      CREATE VIEW, SHOW VIEW, CREATE ROUTINE, ALTER ROUTINE, EVENT, TRIGGER,
                      LOCK TABLES, CREATE TEMPORARY TABLES
                ON *.* TO '%1$s'@'%%' WITH GRANT OPTION;

                REVOKE SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER,
                       CREATE TEMPORARY TABLES, LOCK TABLES, CREATE VIEW, SHOW VIEW,
                       CREATE ROUTINE, ALTER ROUTINE, EVENT, TRIGGER
                ON mysql.* FROM '%1$s'@'%%';

                REVOKE SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER,
                       CREATE TEMPORARY TABLES, LOCK TABLES, CREATE VIEW, SHOW VIEW,
                       CREATE ROUTINE, ALTER ROUTINE, EVENT, TRIGGER
                ON sys.* FROM '%1$s'@'%%';

                FLUSH PRIVILEGES;
                """, mysqlDefaultUser);

        ExecResult result = execCommand(
                containerId,
                List.of("MYSQL_PWD=" + mysqlRootPassword),
                "mysql", "-h", "127.0.0.1", "-uroot", "-e", sql
        );
        if (result.exitCode() != 0) {
            throw new IllegalStateException("Phân quyền MySQL thất bại: " + result.stderr());
        }
    }
}
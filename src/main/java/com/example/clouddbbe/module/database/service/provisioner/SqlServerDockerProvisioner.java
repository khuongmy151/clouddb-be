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
public class SqlServerDockerProvisioner extends AbstractDockerProvisioner {

    private static final float MIN_RAM_GB = 2.0f;

    private final DatabaseRepository databaseRepository;
    private final ActivityLogService activityLogService;

    @Value("${app.sqlserver.sa-password}")
    private String saPassword;

    @Value("${app.sqlserver.default-user}")
    private String defaultUser;

    @Value("${app.sqlserver.pid:Developer}")
    private String mssqlPid;

    @Value("${app.sqlserver.ready-timeout-seconds:180}")
    private int readyTimeoutSeconds;

    public SqlServerDockerProvisioner(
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
        return normalized.equals("sqlserver")
                || normalized.equals("mssql")
                || normalized.equals("microsoftsqlserver");
    }

    @Override
    protected String getImageRepository() {
        return "mcr.microsoft.com/mssql/server";
    }

    @Override
    public String getDefaultUsername() {
        return defaultUser;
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
        if (ramGb < MIN_RAM_GB) {
            throw new BusinessException(
                    "SQL Server yêu cầu tối thiểu 2 GB RAM (gói hiện tại: " + ramGb + " GB)",
                    HttpStatus.BAD_REQUEST
            );
        }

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
                    .withBinds(new Bind(volumeName, new Volume("/var/opt/mssql")))
                    .withNanoCPUs(nanoCpus)
                    .withMemory(memoryBytes);

            CreateContainerResponse container = dockerClient.createContainerCmd(imageName)
                    .withName(containerName)
                    .withHostConfig(hostConfig)
                    .withExposedPorts(containerPort)
                    .withEnv(
                            "ACCEPT_EULA=Y",
                            "MSSQL_SA_PASSWORD=" + saPassword,
                            "MSSQL_PID=" + mssqlPid
                    )
                    .exec();

            containerId = container.getId();
            dockerClient.startContainerCmd(containerId).exec();

            return new StartedContainer(containerId, volumeName);
        } catch (Exception e) {
            log.error("Lỗi tạo/khởi chạy SQL Server container {}: {}", containerName, e.getMessage(), e);
            rollbackResources(containerId, volumeName);
            throw new BusinessException(
                    "Không thể khởi tạo Docker container SQL Server: " + e.getMessage(),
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
            waitForSqlServerReady(containerId, readyTimeoutSeconds);
            createDatabaseAndUser(containerId, rawPassword);

            db.setStatus(DatabaseStatus.RUNNING);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo thành công SQL Server " + db.getVersion() + " (" + db.getName() + ") trên port " + db.getPortContainer()
            );
            log.info("Hoàn tất cấu hình SQL Server container id={} cho dbId={}", containerId, dbId);
        } catch (Exception e) {
            log.error("Lỗi ở bước chờ/phân quyền SQL Server (dbId={}): {}", dbId, e.getMessage(), e);
            rollbackResources(containerId, volumeName);

            db.setStatus(DatabaseStatus.FAILED);
            db.setContainerId(null);
            databaseRepository.save(db);

            activityLogService.logTargetDb(
                    db.getIdUser(),
                    db.getId(),
                    ActionType.CREATE_DB,
                    "Khởi tạo SQL Server thất bại (" + db.getName() + "): " + e.getMessage()
            );
        }
    }

    private void waitForSqlServerReady(String containerId, int timeoutSeconds) throws Exception {
        long startTime = System.currentTimeMillis();
        long deadline = startTime + timeoutSeconds * 1000L;
        int attempt = 0;

        while (System.currentTimeMillis() < deadline) {
            attempt++;
            assertContainerRunning(containerId, "SQL Server");

            ExecResult check = execSqlcmd(containerId, "SELECT 1;");
            if (check.exitCode() == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("SQL Server container {} đã sẵn sàng sau {}s", containerId, elapsed);
                return;
            }

            if (attempt % 5 == 0) {
                long elapsed = (System.currentTimeMillis() - startTime) / 1000;
                log.info("Đang chờ SQL Server container {} khởi tạo... ({}s/{}s)", containerId, elapsed, timeoutSeconds);
            }
            Thread.sleep(2000);
        }
        throw new IllegalStateException("Quá thời gian chờ SQL Server sẵn sàng (" + timeoutSeconds + "s)");
    }

    private void createDatabaseAndUser(String containerId, String rawPassword) throws Exception {
        // Bước 1: Tạo defaultdb trước (tách batch riêng để đảm bảo DB tồn tại trước khi gán DEFAULT_DATABASE)
        ExecResult createDbResult = execSqlcmd(
                containerId,
                "IF DB_ID(N'defaultdb') IS NULL CREATE DATABASE [defaultdb];"
        );
        if (createDbResult.exitCode() != 0) {
            throw new IllegalStateException("Tạo defaultdb thất bại: " + createDbResult.stderr() + " " + createDbResult.stdout());
        }

        // Bước 2: Tạo login thường (không sysadmin), cấp dbcreator, bàn giao quyền sở hữu defaultdb và ẩn DB hệ thống
        String safeUser = defaultUser.replace("]", "]]");
        String escapedPassword = rawPassword.replace("'", "''");

        String sql = String.format("""
                CREATE LOGIN [%1$s]
                WITH PASSWORD = N'%2$s',
                     DEFAULT_DATABASE = [defaultdb],
                     CHECK_POLICY = ON,
                     CHECK_EXPIRATION = OFF;

                ALTER SERVER ROLE [dbcreator] ADD MEMBER [%1$s];
                ALTER AUTHORIZATION ON DATABASE::[defaultdb] TO [%1$s];
                DENY VIEW ANY DATABASE TO [%1$s];
                """, safeUser, escapedPassword);

        ExecResult grantResult = execSqlcmd(containerId, sql);
        if (grantResult.exitCode() != 0) {
            throw new IllegalStateException("Tạo user & phân quyền SQL Server thất bại: " + grantResult.stderr() + " " + grantResult.stdout());
        }
    }

    /**
     * Tự động nhận diện đường dẫn sqlcmd theo phiên bản (2022 dùng mssql-tools18 kèm -C; 2019 dùng mssql-tools).
     * Truyền mật khẩu và câu SQL qua biến môi trường để tránh lỗi escape ký tự đặc biệt trong shell.
     */
    private ExecResult execSqlcmd(String containerId, String tsql) throws InterruptedException {
        String script = """
                if [ -x /opt/mssql-tools18/bin/sqlcmd ]; then
                  /opt/mssql-tools18/bin/sqlcmd -S 127.0.0.1 -U sa -P "$SA_PASS" -C -b -Q "$TSQL_QUERY"
                else
                  /opt/mssql-tools/bin/sqlcmd -S 127.0.0.1 -U sa -P "$SA_PASS" -b -Q "$TSQL_QUERY"
                fi
                """;

        return execCommand(
                containerId,
                List.of(
                        "SA_PASS=" + saPassword,
                        "TSQL_QUERY=" + tsql
                ),
                "sh", "-c", script
        );
    }
}
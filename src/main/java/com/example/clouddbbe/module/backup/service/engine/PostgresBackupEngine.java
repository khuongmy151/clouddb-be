package com.example.clouddbbe.module.backup.service.engine;

import com.github.dockerjava.api.DockerClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

@Component
public class PostgresBackupEngine extends AbstractDockerBackupEngine {

    @Value("${app.postgres.root-password}")
    private String postgresRootPassword;

    public PostgresBackupEngine(@Qualifier("dockerStreamClient") DockerClient dockerStreamClient) {
        super(dockerStreamClient);
    }

    @Override
    public boolean supports(String dbTypeName) {
        return dbTypeName != null && dbTypeName.trim().toLowerCase().contains("postgre");
    }

    @Override
    public String getEngineKey() {
        return "postgresql";
    }

    @Override
    public String getFileExtension() {
        return ".sql.gz";
    }

    @Override
    public void dump(String containerId, Path targetFile) throws Exception {
        execStreamToFile(
                containerId,
                List.of("PGPASSWORD=" + postgresRootPassword),
                targetFile,
                true,
                "pg_dumpall", "-h", "127.0.0.1", "-U", "postgres", "--clean", "--if-exists"
        );
    }

    @Override
    public void restore(String containerId, Path sourceFile) throws Exception {
        String remoteName = "clouddb_restore_" + System.currentTimeMillis() + ".sql.gz";
        String remotePath = "/tmp/" + remoteName;

        String script = """
                set -e
                psql -h 127.0.0.1 -U postgres -d postgres -c "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE pid <> pg_backend_pid() AND datname NOT IN ('postgres', 'template0', 'template1');" >/dev/null 2>&1 || true
                gunzip -c "$BACKUP_FILE" | psql -h 127.0.0.1 -U postgres -d postgres
                """;

        try {
            copyFileToContainer(containerId, sourceFile, "/tmp", remoteName);
            ExecOutput out = execTextCommand(
                    containerId,
                    List.of("PGPASSWORD=" + postgresRootPassword, "BACKUP_FILE=" + remotePath),
                    "sh", "-c", script
            );
            if (out.exitCode() != 0) {
                throw new IllegalStateException(out.errorSummary());
            }
        } finally {
            safeRemoveInContainer(containerId, remotePath);
        }
    }
}
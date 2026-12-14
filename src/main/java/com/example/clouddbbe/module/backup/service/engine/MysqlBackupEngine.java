package com.example.clouddbbe.module.backup.service.engine;

import com.github.dockerjava.api.DockerClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

@Component
public class MysqlBackupEngine extends AbstractDockerBackupEngine {

    @Value("${app.mysql.root-password}")
    private String mysqlRootPassword;

    public MysqlBackupEngine(@Qualifier("dockerStreamClient") DockerClient dockerStreamClient) {
        super(dockerStreamClient);
    }

    @Override
    public boolean supports(String dbTypeName) {
        return dbTypeName != null && dbTypeName.trim().toLowerCase().contains("mysql");
    }

    @Override
    public String getEngineKey() {
        return "mysql";
    }

    @Override
    public String getFileExtension() {
        return ".sql.gz";
    }

    @Override
    public void dump(String containerId, Path targetFile) throws Exception {
        String script = """
                DBS=$(mysql -h 127.0.0.1 -uroot -N -e "SHOW DATABASES" | grep -Ev "^(information_schema|performance_schema|mysql|sys)$" | tr '\\n' ' ')
                if [ -z "$DBS" ]; then
                  DBS="defaultdb"
                fi
                mysqldump -h 127.0.0.1 -uroot --single-transaction --quick --routines --triggers --events --databases $DBS
                """;
        execStreamToFile(
                containerId,
                List.of("MYSQL_PWD=" + mysqlRootPassword),
                targetFile,
                true,
                "sh", "-c", script
        );
    }

    @Override
    public void restore(String containerId, Path sourceFile) throws Exception {
        String remoteName = "clouddb_restore_" + System.currentTimeMillis() + ".sql.gz";
        String remotePath = "/tmp/" + remoteName;

        try {
            copyFileToContainer(containerId, sourceFile, "/tmp", remoteName);
            ExecOutput out = execTextCommand(
                    containerId,
                    List.of("MYSQL_PWD=" + mysqlRootPassword, "BACKUP_FILE=" + remotePath),
                    "sh", "-c", "set -e; gunzip -c \"$BACKUP_FILE\" | mysql -h 127.0.0.1 -uroot"
            );
            if (out.exitCode() != 0) {
                throw new IllegalStateException(out.errorSummary());
            }
        } finally {
            safeRemoveInContainer(containerId, remotePath);
        }
    }
}
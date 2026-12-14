package com.example.clouddbbe.module.backup.service.engine;

import com.github.dockerjava.api.DockerClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

@Component
public class SqlServerBackupEngine extends AbstractDockerBackupEngine {

    @Value("${app.sqlserver.sa-password}")
    private String sqlServerSaPassword;

    public SqlServerBackupEngine(@Qualifier("dockerStreamClient") DockerClient dockerStreamClient) {
        super(dockerStreamClient);
    }

    @Override
    public boolean supports(String dbTypeName) {
        if (dbTypeName == null) return false;
        String normalized = dbTypeName.trim().toLowerCase().replaceAll("\\s+", "");
        return normalized.contains("sqlserver") || normalized.contains("mssql");
    }

    @Override
    public String getEngineKey() {
        return "sqlserver";
    }

    @Override
    public String getFileExtension() {
        return ".tar.gz";
    }

    @Override
    public void dump(String containerId, Path targetFile) throws Exception {
        String tmpDir = "/var/opt/mssql/data/clouddb_bak_" + System.currentTimeMillis();

        String backupAllScript = """
                set -e
                mkdir -p "$TMP_DIR"
                if [ -x /opt/mssql-tools18/bin/sqlcmd ]; then
                  SQLCMD="/opt/mssql-tools18/bin/sqlcmd -S 127.0.0.1 -U sa -P $SA_PASS -C -b"
                else
                  SQLCMD="/opt/mssql-tools/bin/sqlcmd -S 127.0.0.1 -U sa -P $SA_PASS -b"
                fi

                DBS=$($SQLCMD -h -1 -W -Q "SET NOCOUNT ON; SELECT name FROM sys.databases WHERE database_id > 4 AND state = 0;" | tr -d '\\r' | sed '/^$/d')
                if [ -z "$DBS" ]; then
                  echo "Không có database người dùng nào đang ONLINE để sao lưu" >&2
                  exit 1
                fi

                echo "$DBS" | while IFS= read -r db; do
                  escaped_db=$(printf '%s' "$db" | sed 's/]/]]/g')
                  $SQLCMD -Q "BACKUP DATABASE [$escaped_db] TO DISK = N'$TMP_DIR/$db.bak' WITH FORMAT, INIT;"
                done
                """;

        try {
            ExecOutput backupOut = execTextCommand(
                    containerId,
                    List.of("SA_PASS=" + sqlServerSaPassword, "TMP_DIR=" + tmpDir),
                    "sh", "-c", backupAllScript
            );
            if (backupOut.exitCode() != 0) {
                throw new IllegalStateException("BACKUP DATABASE thất bại: " + backupOut.errorSummary());
            }

            execStreamToFile(containerId, List.of(), targetFile, false, "tar", "-czf", "-", "-C", tmpDir, ".");
        } finally {
            safeRemoveInContainer(containerId, tmpDir);
        }
    }

    @Override
    public void restore(String containerId, Path sourceFile) throws Exception {
        long ts = System.currentTimeMillis();
        String remoteArchiveName = "clouddb_restore_" + ts + ".tar.gz";
        String remoteArchivePath = "/tmp/" + remoteArchiveName;
        String extractDir = "/var/opt/mssql/data/clouddb_restore_" + ts;

        String script = """
                set -e
                mkdir -p "$EXTRACT_DIR"
                tar -xzf "$ARCHIVE_FILE" -C "$EXTRACT_DIR"

                if [ -x /opt/mssql-tools18/bin/sqlcmd ]; then
                  SQLCMD="/opt/mssql-tools18/bin/sqlcmd -S 127.0.0.1 -U sa -P $SA_PASS -C -b"
                else
                  SQLCMD="/opt/mssql-tools/bin/sqlcmd -S 127.0.0.1 -U sa -P $SA_PASS -b"
                fi

                found=0
                for bak in "$EXTRACT_DIR"/*.bak; do
                  [ -e "$bak" ] || continue
                  found=1
                  db=$(basename "$bak" .bak)
                  escaped_db=$(printf '%s' "$db" | sed 's/]/]]/g')
                  $SQLCMD -Q "IF DB_ID(N'$escaped_db') IS NOT NULL ALTER DATABASE [$escaped_db] SET SINGLE_USER WITH ROLLBACK IMMEDIATE; RESTORE DATABASE [$escaped_db] FROM DISK = N'$bak' WITH REPLACE; ALTER DATABASE [$escaped_db] SET MULTI_USER;"
                done

                if [ "$found" -eq 0 ]; then
                  echo "Không tìm thấy file .bak nào trong bản sao lưu" >&2
                  exit 1
                fi
                """;

        try {
            copyFileToContainer(containerId, sourceFile, "/tmp", remoteArchiveName);
            ExecOutput out = execTextCommand(
                    containerId,
                    List.of(
                            "SA_PASS=" + sqlServerSaPassword,
                            "ARCHIVE_FILE=" + remoteArchivePath,
                            "EXTRACT_DIR=" + extractDir
                    ),
                    "sh", "-c", script
            );
            if (out.exitCode() != 0) {
                throw new IllegalStateException(out.errorSummary());
            }
        } finally {
            safeRemoveInContainer(containerId, remoteArchivePath);
            safeRemoveInContainer(containerId, extractDir);
        }
    }
}
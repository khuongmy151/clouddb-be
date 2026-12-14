package com.example.clouddbbe.module.backup.service.engine;

import com.github.dockerjava.api.DockerClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.List;

@Component
public class MongoBackupEngine extends AbstractDockerBackupEngine {

    @Value("${app.mongo.root-username:mongoroot}")
    private String mongoRootUsername;

    @Value("${app.mongo.root-password}")
    private String mongoRootPassword;

    public MongoBackupEngine(@Qualifier("dockerStreamClient") DockerClient dockerStreamClient) {
        super(dockerStreamClient);
    }

    @Override
    public boolean supports(String dbTypeName) {
        return dbTypeName != null && dbTypeName.trim().toLowerCase().contains("mongo");
    }

    @Override
    public String getEngineKey() {
        return "mongodb";
    }

    @Override
    public String getFileExtension() {
        return ".archive.gz";
    }

    @Override
    public void dump(String containerId, Path targetFile) throws Exception {
        execStreamToFile(
                containerId,
                List.of(
                        "MONGO_ROOT_USER=" + mongoRootUsername,
                        "MONGO_ROOT_PASS=" + mongoRootPassword
                ),
                targetFile,
                false,
                "sh", "-c",
                "mongodump --host 127.0.0.1 --port 27017 -u \"$MONGO_ROOT_USER\" -p \"$MONGO_ROOT_PASS\" --authenticationDatabase admin --archive --gzip"
        );
    }

    @Override
    public void restore(String containerId, Path sourceFile) throws Exception {
        String remoteName = "clouddb_restore_" + System.currentTimeMillis() + ".archive.gz";
        String remotePath = "/tmp/" + remoteName;

        String script = """
                set -e
                mongorestore --host 127.0.0.1 --port 27017 \
                  -u "$MONGO_ROOT_USER" -p "$MONGO_ROOT_PASS" \
                  --authenticationDatabase admin \
                  --archive="$BACKUP_FILE" --gzip --drop \
                  --nsExclude="admin.*" --nsExclude="config.*" --nsExclude="local.*"
                """;

        try {
            copyFileToContainer(containerId, sourceFile, "/tmp", remoteName);
            ExecOutput out = execTextCommand(
                    containerId,
                    List.of(
                            "MONGO_ROOT_USER=" + mongoRootUsername,
                            "MONGO_ROOT_PASS=" + mongoRootPassword,
                            "BACKUP_FILE=" + remotePath
                    ),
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
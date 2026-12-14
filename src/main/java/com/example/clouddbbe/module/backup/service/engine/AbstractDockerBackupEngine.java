package com.example.clouddbbe.module.backup.service.engine;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.springframework.beans.factory.annotation.Value;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

public abstract class AbstractDockerBackupEngine implements DatabaseBackupEngine {

    protected final DockerClient dockerStreamClient;

    @Value("${app.backup.timeout-seconds:300}")
    protected int backupTimeoutSeconds;

    protected AbstractDockerBackupEngine(DockerClient dockerStreamClient) {
        this.dockerStreamClient = dockerStreamClient;
    }

    protected void execStreamToFile(
            String containerId,
            List<String> env,
            Path targetFile,
            boolean gzipOutput,
            String... cmd
    ) throws Exception {
        ExecCreateCmdResponse execCreate = dockerStreamClient.execCreateCmd(containerId)
                .withAttachStdout(true)
                .withAttachStderr(true)
                .withEnv(env)
                .withCmd(cmd)
                .exec();

        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        try (OutputStream fileOut = new BufferedOutputStream(Files.newOutputStream(targetFile));
             OutputStream out = gzipOutput ? new GZIPOutputStream(fileOut) : fileOut) {

            boolean completed = dockerStreamClient.execStartCmd(execCreate.getId())
                    .exec(new ResultCallback.Adapter<Frame>() {
                        @Override
                        public void onNext(Frame frame) {
                            if (frame == null || frame.getPayload() == null) {
                                return;
                            }
                            try {
                                if (frame.getStreamType() == StreamType.STDERR) {
                                    stderr.write(frame.getPayload());
                                } else {
                                    out.write(frame.getPayload());
                                }
                            } catch (IOException e) {
                                throw new RuntimeException(e);
                            }
                        }
                    })
                    .awaitCompletion(backupTimeoutSeconds, TimeUnit.SECONDS);

            if (!completed) {
                throw new IllegalStateException("Quá thời gian sao lưu (" + backupTimeoutSeconds + "s)");
            }
        }

        Long exitCode = dockerStreamClient.inspectExecCmd(execCreate.getId()).exec().getExitCodeLong();
        if (exitCode == null || exitCode != 0L) {
            String err = stderr.toString(StandardCharsets.UTF_8).trim();
            throw new IllegalStateException("Lệnh sao lưu thoát với mã " + exitCode + (err.isEmpty() ? "" : ": " + err));
        }
    }

    protected ExecOutput execTextCommand(String containerId, List<String> env, String... cmd) throws Exception {
        ExecCreateCmdResponse execCreate = dockerStreamClient.execCreateCmd(containerId)
                .withAttachStdout(true)
                .withAttachStderr(true)
                .withEnv(env)
                .withCmd(cmd)
                .exec();

        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        boolean completed = dockerStreamClient.execStartCmd(execCreate.getId())
                .exec(new ResultCallback.Adapter<Frame>() {
                    @Override
                    public void onNext(Frame frame) {
                        if (frame == null || frame.getPayload() == null) {
                            return;
                        }
                        try {
                            if (frame.getStreamType() == StreamType.STDERR) {
                                stderr.write(frame.getPayload());
                            } else {
                                stdout.write(frame.getPayload());
                            }
                        } catch (IOException ignored) {
                        }
                    }
                })
                .awaitCompletion(backupTimeoutSeconds, TimeUnit.SECONDS);

        if (!completed) {
            throw new IllegalStateException("Quá thời gian thực thi lệnh (" + backupTimeoutSeconds + "s)");
        }

        Long exitCode = dockerStreamClient.inspectExecCmd(execCreate.getId()).exec().getExitCodeLong();
        return new ExecOutput(
                exitCode != null ? exitCode : -1L,
                stdout.toString(StandardCharsets.UTF_8).trim(),
                stderr.toString(StandardCharsets.UTF_8).trim()
        );
    }

    protected void copyFileToContainer(
            String containerId,
            Path localFile,
            String remoteDir,
            String remoteFileName
    ) throws IOException {
        Path tempTar = Files.createTempFile("clouddb-restore-", ".tar");
        try {
            try (TarArchiveOutputStream tarOut = new TarArchiveOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(tempTar)))) {
                tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
                TarArchiveEntry entry = new TarArchiveEntry(remoteFileName);
                entry.setSize(Files.size(localFile));
                entry.setMode(0644);
                tarOut.putArchiveEntry(entry);
                Files.copy(localFile, tarOut);
                tarOut.closeArchiveEntry();
            }

            try (InputStream tarIn = Files.newInputStream(tempTar)) {
                dockerStreamClient.copyArchiveToContainerCmd(containerId)
                        .withTarInputStream(tarIn)
                        .withRemotePath(remoteDir)
                        .exec();
            }
        } finally {
            Files.deleteIfExists(tempTar);
        }
    }

    protected void safeRemoveInContainer(String containerId, String path) {
        try {
            execTextCommand(containerId, List.of(), "rm", "-rf", path);
        } catch (Exception ignored) {
        }
    }

    protected record ExecOutput(long exitCode, String stdout, String stderr) {
        public String errorSummary() {
            return !stderr.isBlank() ? stderr : stdout;
        }
    }
}
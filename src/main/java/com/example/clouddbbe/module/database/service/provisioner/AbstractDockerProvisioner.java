package com.example.clouddbbe.module.database.service.provisioner;

import com.example.clouddbbe.core.exception.BusinessException;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Frame;
import com.github.dockerjava.api.model.StreamType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@RequiredArgsConstructor
public abstract class AbstractDockerProvisioner implements DatabaseProvisioner {

    protected final DockerClient dockerClient;

    protected abstract String getImageRepository();

    @Override
    public void checkDockerConnection() {
        try {
            dockerClient.pingCmd().exec();
        } catch (Exception e) {
            log.error("Không thể kết nối tới Docker Engine: {}", e.getMessage());
            throw new BusinessException(
                    "Không thể kết nối tới Docker Engine. Vui lòng kiểm tra Docker đã chạy và mở cổng kết nối chưa.",
                    HttpStatus.SERVICE_UNAVAILABLE
            );
        }
    }

    @Override
    public String ensureImagePresent(String rawVersion) {
        String versionTag = rawVersion.trim().replaceFirst("^[vV]", "");
        String imageName = getImageRepository() + ":" + versionTag;

        try {
            dockerClient.inspectImageCmd(imageName).exec();
            return imageName;
        } catch (NotFoundException notFoundLocally) {
            log.info("Chưa có image {} trên máy, tiến hành pull từ Docker Hub...", imageName);
            try {
                dockerClient.pullImageCmd(imageName)
                        .start()
                        .awaitCompletion(5, TimeUnit.MINUTES);
                return imageName;
            } catch (NotFoundException invalidTag) {
                throw new BusinessException(
                        "Không tìm thấy Docker image '" + imageName + "'",
                        HttpStatus.BAD_REQUEST
                );
            } catch (Exception e) {
                log.error("Lỗi khi pull image {}: {}", imageName, e.getMessage(), e);
                throw new BusinessException(
                        "Không thể tải Docker image '" + imageName + "': " + e.getMessage(),
                        HttpStatus.INTERNAL_SERVER_ERROR
                );
            }
        }
    }

    protected String createNamedVolume(String containerName) {
        String volumeName = "vol_" + containerName;
        dockerClient.createVolumeCmd().withName(volumeName).exec();
        return volumeName;
    }

    @Override
    public void rollbackResources(String containerId, String volumeName) {
        // Bắt buộc xóa container trước rồi mới xóa volume (tránh lỗi "volume is in use")
        if (containerId != null && !containerId.isBlank()) {
            try {
                dockerClient.removeContainerCmd(containerId).withForce(true).exec();
                log.info("Đã rollback xóa container rác: {}", containerId);
            } catch (Exception ex) {
                log.error("Không thể rollback container {}: {}", containerId, ex.getMessage());
            }
        }
        if (volumeName != null && !volumeName.isBlank()) {
            try {
                dockerClient.removeVolumeCmd(volumeName).exec();
                log.info("Đã rollback xóa Docker volume: {}", volumeName);
            } catch (Exception ex) {
                log.error("Không thể xóa Docker volume {}: {}", volumeName, ex.getMessage());
            }
        }
    }

    protected void assertContainerRunning(String containerId, String label) {
        var state = dockerClient.inspectContainerCmd(containerId).exec().getState();
        if (!Boolean.TRUE.equals(state.getRunning())) {
            throw new IllegalStateException(
                    "Container " + label + " đã dừng đột ngột (exitCode=" + state.getExitCodeLong()
                            + ", oomKilled=" + state.getOOMKilled() + ")"
            );
        }
    }

    protected ExecResult execCommand(String containerId, List<String> env, String... cmd) throws InterruptedException {
        ExecCreateCmdResponse execCreate = dockerClient.execCreateCmd(containerId)
                .withAttachStdout(true)
                .withAttachStderr(true)
                .withEnv(env)
                .withCmd(cmd)
                .exec();

        ByteArrayOutputStream stdout = new ByteArrayOutputStream();
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();

        dockerClient.execStartCmd(execCreate.getId())
                .exec(new ResultCallback.Adapter<Frame>() {
                    @Override
                    public void onNext(Frame frame) {
                        try {
                            if (frame.getStreamType() == StreamType.STDERR) {
                                stderr.write(frame.getPayload());
                            } else {
                                stdout.write(frame.getPayload());
                            }
                        } catch (Exception ignored) {
                        }
                    }
                })
                .awaitCompletion(30, TimeUnit.SECONDS);

        Long exitCode = dockerClient.inspectExecCmd(execCreate.getId()).exec().getExitCodeLong();
        return new ExecResult(
                exitCode != null ? exitCode : -1L,
                stdout.toString(StandardCharsets.UTF_8),
                stderr.toString(StandardCharsets.UTF_8)
        );
    }

    protected record ExecResult(long exitCode, String stdout, String stderr) {}
}
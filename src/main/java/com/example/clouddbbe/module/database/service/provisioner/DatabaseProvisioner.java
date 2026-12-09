package com.example.clouddbbe.module.database.service.provisioner;

import java.nio.file.Path;

public interface DatabaseProvisioner {

    record StartedContainer(String containerId, Path hostVolumePath) {}

    boolean supports(String dbTypeName);

    String getDefaultUsername();

    void checkDockerConnection();

    String ensureImagePresent(String rawVersion);

    StartedContainer createAndStartContainer(
            String imageName,
            String containerName,
            String rawPassword,
            int hostPort,
            int internalPort,
            float cpu,
            float ramGb
    );

    void rollbackResources(String containerId, Path hostVolumePath);

    void waitAndConfigureAsync(Integer dbId, String containerId, Path hostVolumePath, String rawPassword);
}
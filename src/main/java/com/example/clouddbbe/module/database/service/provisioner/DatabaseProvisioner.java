package com.example.clouddbbe.module.database.service.provisioner;

public interface DatabaseProvisioner {

    record StartedContainer(String containerId, String volumeName) {}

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

    void rollbackResources(String containerId, String volumeName);

    void waitAndConfigureAsync(Integer dbId, String containerId, String volumeName, String rawPassword);
}
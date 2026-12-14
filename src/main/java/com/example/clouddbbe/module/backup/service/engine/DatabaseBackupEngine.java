package com.example.clouddbbe.module.backup.service.engine;

import java.nio.file.Path;

public interface DatabaseBackupEngine {

    boolean supports(String dbTypeName);

    String getEngineKey();

    String getFileExtension();

    void dump(String containerId, Path targetFile) throws Exception;

    void restore(String containerId, Path sourceFile) throws Exception;
}
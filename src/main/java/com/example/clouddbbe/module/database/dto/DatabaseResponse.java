package com.example.clouddbbe.module.database.dto;

import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import lombok.Builder;

import java.time.LocalDateTime;

@Builder
public record DatabaseResponse(
        Integer id,
        Integer idTypeDB,
        String version,
        Integer idUser,
        String name,
        String username,
        String password,
        String containerId,
        String host,
        Integer portContainer,
        Float cpu,
        Float ram,
        Float usedStorage,
        Float storage,
        DatabaseStatus status,
        LocalDateTime createdAt
) {}
package com.example.clouddbbe.module.dbconfig.dto;

import lombok.Builder;
import java.time.LocalDateTime;

@Builder
public record VersionResponse(
        Integer id,
        Integer idTypeDB,
        String versionDatabase,
        Boolean isActive,
        LocalDateTime createdAt
) {}
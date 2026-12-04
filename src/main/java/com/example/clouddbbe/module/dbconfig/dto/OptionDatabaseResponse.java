package com.example.clouddbbe.module.dbconfig.dto;

import lombok.Builder;
import java.time.LocalDateTime;

@Builder
public record OptionDatabaseResponse(
        Integer id,
        Integer idTypeDB,
        String name,
        Float cpu,
        Float ram,
        Float storage,
        Boolean isActive,
        LocalDateTime createdAt
) {}
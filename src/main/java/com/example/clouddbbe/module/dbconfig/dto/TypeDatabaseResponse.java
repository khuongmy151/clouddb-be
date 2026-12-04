package com.example.clouddbbe.module.dbconfig.dto;

import lombok.Builder;
import java.time.LocalDateTime;

@Builder
public record TypeDatabaseResponse(
        Integer id,
        String name,
        Integer port,
        Boolean isActive,
        Long dbCount,
        LocalDateTime createdAt
) {}
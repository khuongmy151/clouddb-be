package com.example.clouddbbe.module.database.dto;

import lombok.Builder;

@Builder
public record AdminDatabaseSummaryResponse(
        long total,
        long running,
        long stopped,
        long creating,
        long failed
) {}
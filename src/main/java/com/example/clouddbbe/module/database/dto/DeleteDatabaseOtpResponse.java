package com.example.clouddbbe.module.database.dto;

public record DeleteDatabaseOtpResponse(
        boolean requiresOtp,
        String maskedEmail,
        int expirationMinutes,
        long cooldownSeconds,
        String message
) {}

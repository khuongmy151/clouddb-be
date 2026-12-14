package com.example.clouddbbe.module.backup.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

public record UpdateBackupConfigRequest(
        @NotBlank(message = "Giờ sao lưu không được để trống")
        @Pattern(
                regexp = "^([01]\\d|2[0-3]):[0-5]\\d$",
                message = "Giờ sao lưu phải theo định dạng HH:mm (00:00 - 23:59)"
        )
        String backupTime,

        @NotNull(message = "Số ngày lưu trữ không được để trống")
        @Min(value = 1, message = "Số ngày lưu trữ tối thiểu là 1 ngày")
        @Max(value = 90, message = "Số ngày lưu trữ tối đa là 90 ngày")
        Integer retentionDays
) {}
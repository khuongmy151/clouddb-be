package com.example.clouddbbe.module.dbconfig.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record TypeDatabaseRequest(
        @NotBlank(message = "Tên loại database không được để trống")
        @Size(max = 50, message = "Tên loại database không vượt quá 50 ký tự")
        String name,

        @NotNull(message = "Port không được để trống")
        @Positive(message = "Port phải là số dương")
        Integer port
) {}
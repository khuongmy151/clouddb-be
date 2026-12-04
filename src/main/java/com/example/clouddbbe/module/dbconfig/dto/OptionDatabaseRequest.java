package com.example.clouddbbe.module.dbconfig.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record OptionDatabaseRequest(
        @NotNull(message = "ID loại database không được để trống")
        Integer idTypeDB,

        @NotBlank(message = "Tên option không được để trống")
        @Size(max = 50, message = "Tên option không vượt quá 50 ký tự")
        String name,

        @NotNull(message = "CPU không được để trống")
        @DecimalMin(value = "0.1", message = "CPU phải lớn hơn hoặc bằng 0.1")
        Float cpu,

        @NotNull(message = "RAM không được để trống")
        @DecimalMin(value = "0.5", message = "RAM phải lớn hơn hoặc bằng 0.5")
        Float ram,

        @NotNull(message = "Storage không được để trống")
        @DecimalMin(value = "1.0", message = "Storage phải lớn hơn hoặc bằng 1")
        Float storage
) {}
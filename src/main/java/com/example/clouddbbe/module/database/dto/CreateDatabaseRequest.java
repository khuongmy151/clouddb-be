package com.example.clouddbbe.module.database.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateDatabaseRequest(
        @NotBlank(message = "Tên database không được để trống")
        @Size(min = 2, max = 50, message = "Tên database phải từ 2 đến 50 ký tự")
        @Pattern(regexp = "^[a-zA-Z0-9_-]+$", message = "Tên database chỉ chứa chữ cái, số, dấu gạch dưới hoặc gạch ngang")
        String name,

        @NotNull(message = "Vui lòng chọn loại database")
        Integer idTypeDB,

        @NotNull(message = "Vui lòng chọn phiên bản database")
        Integer idVersion,

        @NotNull(message = "Vui lòng chọn gói tài nguyên")
        Integer idOption
) {}
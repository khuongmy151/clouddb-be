package com.example.clouddbbe.module.dbconfig.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record VersionRequest(
        @NotNull(message = "ID loại database không được để trống")
        Integer idTypeDB,

        @NotBlank(message = "Phiên bản database không được để trống")
        @Size(max = 20, message = "Phiên bản không vượt quá 20 ký tự")
        String versionDatabase
) {}
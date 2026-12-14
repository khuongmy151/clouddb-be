package com.example.clouddbbe.module.backup.service.impl;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.backup.dto.BackupConfigResponse;
import com.example.clouddbbe.module.backup.dto.UpdateBackupConfigRequest;
import com.example.clouddbbe.module.backup.service.BackupConfigService;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

@Service
@RequiredArgsConstructor
public class BackupConfigServiceImpl implements BackupConfigService {

    private static final DateTimeFormatter HH_MM_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");

    private final TypeDatabaseRepository typeDatabaseRepository;

    @Override
    @Transactional(readOnly = true)
    public List<BackupConfigResponse> getAllConfigs() {
        return typeDatabaseRepository.findAll(Sort.by(Sort.Direction.ASC, "id"))
                .stream()
                .map(this::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public BackupConfigResponse updateConfig(Integer idTypeDB, UpdateBackupConfigRequest request) {
        TypeDatabase typeDb = typeDatabaseRepository.findById(idTypeDB)
                .orElseThrow(() -> new BusinessException(
                        "Không tìm thấy loại database id=" + idTypeDB,
                        HttpStatus.NOT_FOUND
                ));

        LocalTime parsedTime = LocalTime.parse(request.backupTime(), HH_MM_FORMATTER);
        if (!parsedTime.equals(typeDb.getBackupTime())) {
            typeDb.setLastBackupDate(null);
        }

        typeDb.setBackupTime(parsedTime);
        typeDb.setRetentionDays(request.retentionDays());

        TypeDatabase saved = typeDatabaseRepository.save(typeDb);
        return toResponse(saved);
    }

    private BackupConfigResponse toResponse(TypeDatabase typeDb) {
        LocalTime time = typeDb.getBackupTime() != null ? typeDb.getBackupTime() : LocalTime.of(2, 0);
        int retention = typeDb.getRetentionDays() != null ? typeDb.getRetentionDays() : 7;

        return new BackupConfigResponse(
                typeDb.getId(),
                typeDb.getName(),
                typeDb.getIsActive(),
                time.format(HH_MM_FORMATTER),
                retention,
                typeDb.getLastBackupDate()
        );
    }
}
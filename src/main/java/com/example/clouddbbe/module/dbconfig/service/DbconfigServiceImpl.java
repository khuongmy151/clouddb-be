package com.example.clouddbbe.module.dbconfig.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.module.database.repository.DatabaseRepository;
import com.example.clouddbbe.module.dbconfig.dto.*;
import com.example.clouddbbe.module.dbconfig.entity.OptionDatabase;
import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import com.example.clouddbbe.module.dbconfig.entity.Version;
import com.example.clouddbbe.module.dbconfig.repository.OptionDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.TypeDatabaseRepository;
import com.example.clouddbbe.module.dbconfig.repository.VersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class DbconfigServiceImpl implements DbconfigService {

    private final TypeDatabaseRepository typeDatabaseRepository;
    private final VersionRepository versionRepository;
    private final OptionDatabaseRepository optionDatabaseRepository;
    private final DatabaseRepository databaseRepository;

    /** Port hệ thống không được gán cho database */
    private static final Set<Integer> RESERVED_PORTS = Set.of(22, 80, 443, 8080, 9999);

    // ==================== TYPE DATABASE ====================

    @Override
    public List<TypeDatabaseResponse> getAllTypeDatabases() {
        return typeDatabaseRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(this::mapToTypeResponse)
                .collect(Collectors.toList());
    }

    @Override
    public TypeDatabaseResponse createTypeDatabase(TypeDatabaseRequest request) {
        String name = request.name().trim();
        validatePortNotReserved(request.port());

        if (typeDatabaseRepository.existsByNameAndPort(name, request.port())) {
            throw new BusinessException("Cặp (tên, port) đã tồn tại", HttpStatus.CONFLICT);
        }

        TypeDatabase typeDatabase = TypeDatabase.builder()
                .name(name)
                .port(request.port())
                .build();

        return mapToTypeResponse(typeDatabaseRepository.save(typeDatabase));
    }

    @Override
    @Transactional
    public TypeDatabaseResponse updateTypeDatabase(Integer id, TypeDatabaseRequest request) {
        TypeDatabase typeDatabase = typeDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy loại database với ID: " + id, HttpStatus.NOT_FOUND));

        String newName = request.name().trim();
        validatePortNotReserved(request.port());

        // 1. Check trùng cặp (name, port)
        boolean changedNameOrPort = !typeDatabase.getName().equalsIgnoreCase(newName)
                || !typeDatabase.getPort().equals(request.port());
        if (changedNameOrPort && typeDatabaseRepository.existsByNameAndPortAndIdNot(newName, request.port(), id)) {
            throw new BusinessException("Cặp (tên, port) đã tồn tại", HttpStatus.CONFLICT);
        }

        // 2. Check nếu đổi Port mà đang có DB sử dụng -> Chặn
        if (!typeDatabase.getPort().equals(request.port())) {
            if (databaseRepository.existsByIdTypeDB(id)) {
                throw new BusinessException(
                        "Không thể đổi Port vì đang có database sử dụng loại này",
                        HttpStatus.BAD_REQUEST
                );
            }
        }

        typeDatabase.setName(newName);
        typeDatabase.setPort(request.port());

        return mapToTypeResponse(typeDatabaseRepository.save(typeDatabase));
    }

    @Override
    @Transactional
    public void deleteTypeDatabase(Integer id) {
        TypeDatabase typeDatabase = typeDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy loại database với ID: " + id, HttpStatus.NOT_FOUND));

        // Chặn nếu có DB đang dùng
        if (databaseRepository.existsByIdTypeDB(id)) {
            throw new BusinessException(
                    "Không thể xóa loại database này vì đang có database sử dụng",
                    HttpStatus.BAD_REQUEST
            );
        }

        // Chặn nếu còn Version / Option con
        if (versionRepository.countByTypeDatabaseId(id) > 0) {
            throw new BusinessException(
                    "Không thể xóa loại database này vì vẫn còn phiên bản trực thuộc",
                    HttpStatus.BAD_REQUEST
            );
        }
        if (optionDatabaseRepository.countByTypeDatabaseId(id) > 0) {
            throw new BusinessException(
                    "Không thể xóa loại database này vì vẫn còn gói cấu hình trực thuộc",
                    HttpStatus.BAD_REQUEST
            );
        }

        typeDatabaseRepository.delete(typeDatabase);
    }

    @Override
    @Transactional
    public TypeDatabaseResponse toggleTypeActive(Integer id, Boolean isActive) {
        TypeDatabase typeDatabase = typeDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy loại database với ID: " + id, HttpStatus.NOT_FOUND));

        if (isActive == null) {
            throw new BusinessException("Trạng thái isActive không được để trống", HttpStatus.BAD_REQUEST);
        }
        typeDatabase.setIsActive(isActive);
        return mapToTypeResponse(typeDatabaseRepository.save(typeDatabase));
    }

    // ==================== VERSION ====================

    @Override
    public List<VersionResponse> getVersionsByType(Integer idTypeDB) {
        if (!typeDatabaseRepository.existsById(idTypeDB)) {
            throw new BusinessException("Không tìm thấy loại database với ID: " + idTypeDB, HttpStatus.NOT_FOUND);
        }
        return versionRepository.findByTypeDatabaseIdOrderByCreatedAtDesc(idTypeDB).stream()
                .map(this::mapToVersionResponse)
                .collect(Collectors.toList());
    }

    @Override
    public VersionResponse createVersion(VersionRequest request) {
        TypeDatabase typeDatabase = typeDatabaseRepository.findById(request.idTypeDB())
                .orElseThrow(() -> new BusinessException("Không tìm thấy loại database", HttpStatus.NOT_FOUND));

        String versionDb = request.versionDatabase().trim();
        if (versionRepository.existsByTypeDatabaseIdAndVersionDatabase(request.idTypeDB(), versionDb)) {
            throw new BusinessException("Phiên bản này đã tồn tại cho loại database đã chọn", HttpStatus.CONFLICT);
        }

        Version version = Version.builder()
                .typeDatabase(typeDatabase)
                .versionDatabase(versionDb)
                .build();

        return mapToVersionResponse(versionRepository.save(version));
    }

    @Override
    @Transactional
    public VersionResponse updateVersion(Integer id, VersionRequest request) {
        Version version = versionRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy phiên bản với ID: " + id, HttpStatus.NOT_FOUND));

        if (!version.getTypeDatabase().getId().equals(request.idTypeDB())) {
            throw new BusinessException("Không được phép thay đổi loại database của phiên bản", HttpStatus.BAD_REQUEST);
        }

        String newVersion = request.versionDatabase().trim();
        if (!version.getVersionDatabase().equalsIgnoreCase(newVersion)) {
            if (versionRepository.existsByTypeDatabaseIdAndVersionDatabaseAndIdNot(
                    request.idTypeDB(), newVersion, id)) {
                throw new BusinessException("Phiên bản này đã tồn tại cho loại database đã chọn", HttpStatus.CONFLICT);
            }
        }

        version.setVersionDatabase(newVersion);
        return mapToVersionResponse(versionRepository.save(version));
    }

    @Override
    @Transactional
    public void deleteVersion(Integer id) {
        Version version = versionRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy phiên bản với ID: " + id, HttpStatus.NOT_FOUND));

        boolean isUsed = databaseRepository.existsByIdTypeDBAndVersion(
                version.getTypeDatabase().getId(),
                version.getVersionDatabase()
        );
        if (isUsed) {
            throw new BusinessException(
                    "Không thể xóa phiên bản này vì đang có database sử dụng",
                    HttpStatus.BAD_REQUEST
            );
        }

        versionRepository.delete(version);
    }

    @Override
    @Transactional
    public VersionResponse toggleVersionActive(Integer id, Boolean isActive) {
        Version version = versionRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy phiên bản với ID: " + id, HttpStatus.NOT_FOUND));

        if (isActive == null) {
            throw new BusinessException("Trạng thái isActive không được để trống", HttpStatus.BAD_REQUEST);
        }
        version.setIsActive(isActive);
        return mapToVersionResponse(versionRepository.save(version));
    }

    // ==================== OPTION DATABASE ====================

    @Override
    public List<OptionDatabaseResponse> getOptionsByType(Integer idTypeDB) {
        if (!typeDatabaseRepository.existsById(idTypeDB)) {
            throw new BusinessException("Không tìm thấy loại database với ID: " + idTypeDB, HttpStatus.NOT_FOUND);
        }
        return optionDatabaseRepository.findByTypeDatabaseIdOrderByCreatedAtDesc(idTypeDB).stream()
                .map(this::mapToOptionResponse)
                .collect(Collectors.toList());
    }

    @Override
    public OptionDatabaseResponse createOption(OptionDatabaseRequest request) {
        TypeDatabase typeDatabase = typeDatabaseRepository.findById(request.idTypeDB())
                .orElseThrow(() -> new BusinessException("Không tìm thấy loại database", HttpStatus.NOT_FOUND));

        if (request.cpu() < 0.1f) {
            throw new BusinessException("CPU phải lớn hơn hoặc bằng 0.1", HttpStatus.BAD_REQUEST);
        }
        if (request.ram() < 0.5f) {
            throw new BusinessException("RAM phải lớn hơn hoặc bằng 0.5", HttpStatus.BAD_REQUEST);
        }
        if (request.storage() < 1f) {
            throw new BusinessException("Storage phải lớn hơn hoặc bằng 1", HttpStatus.BAD_REQUEST);
        }

        String name = request.name().trim();
        if (optionDatabaseRepository.existsByTypeDatabaseIdAndName(request.idTypeDB(), name)) {
            throw new BusinessException("Tên option này đã tồn tại cho loại database đã chọn", HttpStatus.CONFLICT);
        }

        OptionDatabase option = OptionDatabase.builder()
                .typeDatabase(typeDatabase)
                .name(name)
                .cpu(request.cpu())
                .ram(request.ram())
                .storage(request.storage())
                .build();

        return mapToOptionResponse(optionDatabaseRepository.save(option));
    }

    @Override
    @Transactional
    public OptionDatabaseResponse updateOption(Integer id, OptionDatabaseRequest request) {
        OptionDatabase option = optionDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy option với ID: " + id, HttpStatus.NOT_FOUND));

        if (request.cpu() < 0.1f) {
            throw new BusinessException("CPU phải lớn hơn hoặc bằng 0.1", HttpStatus.BAD_REQUEST);
        }
        if (request.ram() < 0.5f) {
            throw new BusinessException("RAM phải lớn hơn hoặc bằng 0.5", HttpStatus.BAD_REQUEST);
        }
        if (request.storage() < 1f) {
            throw new BusinessException("Storage phải lớn hơn hoặc bằng 1", HttpStatus.BAD_REQUEST);
        }

        if (!option.getTypeDatabase().getId().equals(request.idTypeDB())) {
            throw new BusinessException("Không được phép thay đổi loại database của option", HttpStatus.BAD_REQUEST);
        }

        String newName = request.name().trim();
        if (!option.getName().equalsIgnoreCase(newName)) {
            if (optionDatabaseRepository.existsByTypeDatabaseIdAndNameAndIdNot(
                    request.idTypeDB(), newName, id)) {
                throw new BusinessException("Tên option này đã tồn tại cho loại database đã chọn", HttpStatus.CONFLICT);
            }
        }

        option.setName(newName);
        option.setCpu(request.cpu());
        option.setRam(request.ram());
        option.setStorage(request.storage());

        return mapToOptionResponse(optionDatabaseRepository.save(option));
    }

    @Override
    @Transactional
    public void deleteOption(Integer id) {
        OptionDatabase option = optionDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy option với ID: " + id, HttpStatus.NOT_FOUND));

        optionDatabaseRepository.delete(option);
    }

    @Override
    @Transactional
    public OptionDatabaseResponse toggleOptionActive(Integer id, Boolean isActive) {
        OptionDatabase option = optionDatabaseRepository.findById(id)
                .orElseThrow(() -> new BusinessException("Không tìm thấy option với ID: " + id, HttpStatus.NOT_FOUND));

        if (isActive == null) {
            throw new BusinessException("Trạng thái isActive không được để trống", HttpStatus.BAD_REQUEST);
        }
        option.setIsActive(isActive);
        return mapToOptionResponse(optionDatabaseRepository.save(option));
    }

    // ==================== HELPERS ====================

    private void validatePortNotReserved(Integer port) {
        if (RESERVED_PORTS.contains(port)) {
            throw new BusinessException(
                    "Port " + port + " là port hệ thống đang được sử dụng, không thể gán cho database",
                    HttpStatus.BAD_REQUEST
            );
        }
    }

    // ==================== MAPPERS ====================

    private TypeDatabaseResponse mapToTypeResponse(TypeDatabase entity) {
        long dbCount = databaseRepository.countByIdTypeDB(entity.getId());
        return TypeDatabaseResponse.builder()
                .id(entity.getId())
                .name(entity.getName())
                .port(entity.getPort())
                .isActive(entity.getIsActive())
                .dbCount(dbCount)
                .createdAt(entity.getCreatedAt())
                .build();
    }

    private VersionResponse mapToVersionResponse(Version entity) {
        return VersionResponse.builder()
                .id(entity.getId())
                .idTypeDB(entity.getTypeDatabase().getId())
                .versionDatabase(entity.getVersionDatabase())
                .isActive(entity.getIsActive())
                .createdAt(entity.getCreatedAt())
                .build();
    }

    private OptionDatabaseResponse mapToOptionResponse(OptionDatabase entity) {
        return OptionDatabaseResponse.builder()
                .id(entity.getId())
                .idTypeDB(entity.getTypeDatabase().getId())
                .name(entity.getName())
                .cpu(entity.getCpu())
                .ram(entity.getRam())
                .storage(entity.getStorage())
                .isActive(entity.getIsActive())
                .createdAt(entity.getCreatedAt())
                .build();
    }
}
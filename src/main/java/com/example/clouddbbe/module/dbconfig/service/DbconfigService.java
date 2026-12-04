package com.example.clouddbbe.module.dbconfig.service;

import com.example.clouddbbe.module.dbconfig.dto.*;

import java.util.List;

public interface DbconfigService {

    // ==================== TYPE DATABASE ====================
    List<TypeDatabaseResponse> getAllTypeDatabases();
    TypeDatabaseResponse createTypeDatabase(TypeDatabaseRequest request);
    TypeDatabaseResponse updateTypeDatabase(Integer id, TypeDatabaseRequest request);
    void deleteTypeDatabase(Integer id);

    // ==================== VERSION ====================
    List<VersionResponse> getVersionsByType(Integer idTypeDB);
    VersionResponse createVersion(VersionRequest request);
    VersionResponse updateVersion(Integer id, VersionRequest request);
    void deleteVersion(Integer id);

    // ==================== OPTION DATABASE ====================
    List<OptionDatabaseResponse> getOptionsByType(Integer idTypeDB);
    OptionDatabaseResponse createOption(OptionDatabaseRequest request);
    OptionDatabaseResponse updateOption(Integer id, OptionDatabaseRequest request);
    void deleteOption(Integer id);


    TypeDatabaseResponse toggleTypeActive(Integer id, Boolean isActive);
    VersionResponse toggleVersionActive(Integer id, Boolean isActive);
    OptionDatabaseResponse toggleOptionActive(Integer id, Boolean isActive);
}
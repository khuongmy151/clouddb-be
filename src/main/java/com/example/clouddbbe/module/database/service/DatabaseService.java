package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.core.response.PaginationResponse;
import com.example.clouddbbe.module.database.dto.AdminDatabaseResponse;
import com.example.clouddbbe.module.database.dto.AdminDatabaseSummaryResponse;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;

import java.util.List;

public interface DatabaseService {

    DatabaseResponse createDatabase(String currentUsername, CreateDatabaseRequest request);

    DatabaseResponse stopDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse startDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse restartDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse getDatabaseDetail(String currentUsername, Integer databaseId);

    List<DatabaseResponse> getMyDatabases(String currentUsername);

    PaginationResponse<AdminDatabaseResponse> getAllDatabasesForAdmin(
            String keyword,
            DatabaseStatus status,
            Integer idTypeDB,
            int page,
            int size,
            String sortBy,
            String sortDir
    );

    AdminDatabaseSummaryResponse getAdminDatabaseSummary();

    void deleteDatabase(String currentUsername, Integer databaseId);
}
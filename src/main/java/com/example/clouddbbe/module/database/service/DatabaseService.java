package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.module.database.dto.*;
import com.example.clouddbbe.core.response.PaginationResponse;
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

    DeleteDatabaseOtpResponse requestDeleteOtp(String currentUsername, Integer databaseId);
    void deleteDatabase(String currentUsername, Integer databaseId, String otp);

    void deleteDatabase(String currentUsername, Integer databaseId);
}
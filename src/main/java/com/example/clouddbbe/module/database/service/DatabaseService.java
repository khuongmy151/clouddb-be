package com.example.clouddbbe.module.database.service;

import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;

import java.util.List;

public interface DatabaseService {

    DatabaseResponse createDatabase(String currentUsername, CreateDatabaseRequest request);

    DatabaseResponse stopDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse startDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse restartDatabase(String currentUsername, Integer databaseId);

    DatabaseResponse getDatabaseDetail(String currentUsername, Integer databaseId);

    List<DatabaseResponse> getMyDatabases(String currentUsername);
}
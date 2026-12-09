package com.example.clouddbbe.module.database.controller;

import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.database.service.DatabaseService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/databases")
@RequiredArgsConstructor
public class DatabaseController {

    private final DatabaseService databaseService;

    // 1. Dựng (khởi tạo) database (MySQL / PostgreSQL) - trả về 202 ACCEPTED
    @PostMapping
    public ResponseEntity<DatabaseResponse> createDatabase(
            Authentication authentication,
            @Valid @RequestBody CreateDatabaseRequest request
    ) {
        DatabaseResponse response = databaseService.createDatabase(authentication.getName(), request);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    // 2. Dừng container (STOP)
    @PostMapping("/{id}/stop")
    public ResponseEntity<DatabaseResponse> stopDatabase(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.stopDatabase(authentication.getName(), id));
    }

    // 3. Tiếp tục chạy container (CONTINUE / START)
    @PostMapping("/{id}/start")
    public ResponseEntity<DatabaseResponse> startDatabase(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.startDatabase(authentication.getName(), id));
    }

    // 4. Khởi động lại container (RESTART)
    @PostMapping("/{id}/restart")
    public ResponseEntity<DatabaseResponse> restartDatabase(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.restartDatabase(authentication.getName(), id));
    }

    // 5. Xem chi tiết & trạng thái (dùng cho Frontend poll CREATING -> RUNNING và lấy password đã giải mã)
    @GetMapping("/{id}")
    public ResponseEntity<DatabaseResponse> getDatabaseDetail(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.getDatabaseDetail(authentication.getName(), id));
    }

    // 6. Danh sách database của user hiện tại
    @GetMapping
    public ResponseEntity<List<DatabaseResponse>> getMyDatabases(Authentication authentication) {
        return ResponseEntity.ok(databaseService.getMyDatabases(authentication.getName()));
    }
}
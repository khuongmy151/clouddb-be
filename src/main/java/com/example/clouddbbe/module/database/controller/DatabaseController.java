package com.example.clouddbbe.module.database.controller;

import com.example.clouddbbe.core.response.PaginationResponse;
import com.example.clouddbbe.module.database.dto.AdminDatabaseResponse;
import com.example.clouddbbe.module.database.dto.AdminDatabaseSummaryResponse;
import com.example.clouddbbe.module.database.dto.CreateDatabaseRequest;
import com.example.clouddbbe.module.database.dto.DatabaseResponse;
import com.example.clouddbbe.module.database.dto.DeleteDatabaseOtpResponse;
import com.example.clouddbbe.module.database.dto.DeleteDatabaseRequest;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import com.example.clouddbbe.module.database.service.DatabaseLogService;
import com.example.clouddbbe.module.database.service.DatabaseService;
import com.example.clouddbbe.module.monitoring.dto.DatabaseResourcesResponse;
import com.example.clouddbbe.module.monitoring.service.MonitoringService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.nio.charset.StandardCharsets;
import java.util.List;

@RestController
@RequestMapping("/databases")
@RequiredArgsConstructor
public class DatabaseController {

    private final DatabaseService databaseService;
    private final DatabaseLogService databaseLogService;
    private final MonitoringService monitoringService;

    // 1. Dựng (khởi tạo) database - trả về 202 ACCEPTED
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

    // 5. Xem chi tiết & trạng thái
    @GetMapping("/{id}")
    public ResponseEntity<DatabaseResponse> getDatabaseDetail(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.getDatabaseDetail(authentication.getName(), id));
    }

    // 5b. Xem chỉ số và lịch sử sử dụng tài nguyên của database
    @GetMapping("/{id}/resources")
    public ResponseEntity<DatabaseResourcesResponse> getDatabaseResources(
            Authentication authentication,
            @PathVariable Integer id,
            @RequestParam(defaultValue = "24") int hours,
            @RequestParam(defaultValue = "false") boolean refresh
    ) {
        return ResponseEntity.ok(
                monitoringService.getDatabaseResources(authentication.getName(), id, hours, refresh)
        );
    }

    // 6. Danh sách database của user hiện tại
    @GetMapping
    public ResponseEntity<List<DatabaseResponse>> getMyDatabases(Authentication authentication) {
        return ResponseEntity.ok(databaseService.getMyDatabases(authentication.getName()));
    }

    // 6a. Yêu cầu gửi mã OTP xác nhận xóa database
    @PostMapping("/{id}/delete-otp")
    public ResponseEntity<DeleteDatabaseOtpResponse> requestDeleteOtp(
            Authentication authentication,
            @PathVariable Integer id
    ) {
        return ResponseEntity.ok(databaseService.requestDeleteOtp(authentication.getName(), id));
    }

    // 6b. Xóa database (xác thực OTP nếu không phải FAILED, gỡ container, Named Volume và xóa mềm)
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteDatabase(
            Authentication authentication,
            @PathVariable Integer id,
            @RequestBody(required = false) DeleteDatabaseRequest request
    ) {
        String otp = request != null ? request.otp() : null;
        databaseService.deleteDatabase(authentication.getName(), id, otp);
        return ResponseEntity.noContent().build();
    }

    // 6c. Stream log container realtime qua SSE (mặc định 200 dòng gần nhất)
    @GetMapping(value = "/{id}/logs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamDatabaseLogs(
            Authentication authentication,
            @PathVariable Integer id,
            @RequestParam(defaultValue = "200") int tail
    ) {
        return databaseLogService.streamLogs(authentication.getName(), id, tail);
    }

    // 6d. Tải file log container (tối đa 2.000 dòng gần nhất)
    @GetMapping("/{id}/logs/download")
    public ResponseEntity<byte[]> downloadDatabaseLogs(
            Authentication authentication,
            @PathVariable Integer id,
            @RequestParam(defaultValue = "2000") int tail
    ) {
        DatabaseLogService.DownloadLogResult result =
                databaseLogService.downloadLogs(authentication.getName(), id, tail);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(new MediaType("text", "plain", StandardCharsets.UTF_8));
        headers.setContentDisposition(
                ContentDisposition.attachment()
                        .filename(result.filename(), StandardCharsets.UTF_8)
                        .build()
        );
        return ResponseEntity.ok().headers(headers).body(result.content());
    }

    // 7. [ADMIN] Danh sách toàn bộ database trên hệ thống
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin")
    public ResponseEntity<PaginationResponse<AdminDatabaseResponse>> getAllDatabasesForAdmin(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) DatabaseStatus status,
            @RequestParam(required = false) Integer idTypeDB,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size,
            @RequestParam(defaultValue = "createdAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir
    ) {
        return ResponseEntity.ok(
                databaseService.getAllDatabasesForAdmin(keyword, status, idTypeDB, page, size, sortBy, sortDir)
        );
    }

    // 8. [ADMIN] Thống kê nhanh số lượng database theo trạng thái
    @PreAuthorize("hasRole('ADMIN')")
    @GetMapping("/admin/summary")
    public ResponseEntity<AdminDatabaseSummaryResponse> getAdminDatabaseSummary() {
        return ResponseEntity.ok(databaseService.getAdminDatabaseSummary());
    }
}

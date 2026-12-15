package com.example.clouddbbe.module.monitoring.controller;

import com.example.clouddbbe.module.monitoring.dto.SystemMonitoringResponse;
import com.example.clouddbbe.module.monitoring.service.MonitoringService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/admin/monitoring")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class MonitoringController {

    private final MonitoringService monitoringService;

    @GetMapping
    public ResponseEntity<SystemMonitoringResponse> getSystemMonitoring(
            @RequestParam(defaultValue = "1") int periodHours,
            @RequestParam(defaultValue = "cpu") String sortBy,
            @RequestParam(required = false) Integer idTypeDB,
            @RequestParam(defaultValue = "false") boolean refresh
    ) {
        return ResponseEntity.ok(
                monitoringService.getSystemMonitoring(periodHours, sortBy, idTypeDB, refresh)
        );
    }
}
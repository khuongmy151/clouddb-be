package com.example.clouddbbe.module.dbconfig.controller;

import com.example.clouddbbe.module.dbconfig.dto.*;
import com.example.clouddbbe.module.dbconfig.service.DbconfigService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/dbconfig")
@RequiredArgsConstructor
public class DbconfigController {

    private final DbconfigService dbconfigService;

    // ==================== TYPE DATABASE ====================

    @GetMapping("/types")
    public ResponseEntity<List<TypeDatabaseResponse>> getAllTypeDatabases() {
        return ResponseEntity.ok(dbconfigService.getAllTypeDatabases());
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/types")
    public ResponseEntity<TypeDatabaseResponse> createTypeDatabase(@Valid @RequestBody TypeDatabaseRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(dbconfigService.createTypeDatabase(request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/types/{id}")
    public ResponseEntity<TypeDatabaseResponse> updateTypeDatabase(
            @PathVariable Integer id,
            @Valid @RequestBody TypeDatabaseRequest request
    ) {
        return ResponseEntity.ok(dbconfigService.updateTypeDatabase(id, request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/types/{id}/active")
    public ResponseEntity<TypeDatabaseResponse> toggleTypeActive(
            @PathVariable Integer id,
            @RequestParam Boolean isActive
    ) {
        return ResponseEntity.ok(dbconfigService.toggleTypeActive(id, isActive));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/types/{id}")
    public ResponseEntity<Void> deleteTypeDatabase(@PathVariable Integer id) {
        dbconfigService.deleteTypeDatabase(id);
        return ResponseEntity.noContent().build();
    }

    // ==================== VERSION ====================

    @GetMapping("/versions")
    public ResponseEntity<List<VersionResponse>> getVersionsByType(@RequestParam Integer idTypeDB) {
        return ResponseEntity.ok(dbconfigService.getVersionsByType(idTypeDB));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/versions")
    public ResponseEntity<VersionResponse> createVersion(@Valid @RequestBody VersionRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(dbconfigService.createVersion(request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/versions/{id}")
    public ResponseEntity<VersionResponse> updateVersion(
            @PathVariable Integer id,
            @Valid @RequestBody VersionRequest request
    ) {
        return ResponseEntity.ok(dbconfigService.updateVersion(id, request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/versions/{id}/active")
    public ResponseEntity<VersionResponse> toggleVersionActive(
            @PathVariable Integer id,
            @RequestParam Boolean isActive
    ) {
        return ResponseEntity.ok(dbconfigService.toggleVersionActive(id, isActive));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/versions/{id}")
    public ResponseEntity<Void> deleteVersion(@PathVariable Integer id) {
        dbconfigService.deleteVersion(id);
        return ResponseEntity.noContent().build();
    }

    // ==================== OPTION DATABASE ====================

    @GetMapping("/options")
    public ResponseEntity<List<OptionDatabaseResponse>> getOptionsByType(@RequestParam Integer idTypeDB) {
        return ResponseEntity.ok(dbconfigService.getOptionsByType(idTypeDB));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PostMapping("/options")
    public ResponseEntity<OptionDatabaseResponse> createOption(@Valid @RequestBody OptionDatabaseRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(dbconfigService.createOption(request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PutMapping("/options/{id}")
    public ResponseEntity<OptionDatabaseResponse> updateOption(
            @PathVariable Integer id,
            @Valid @RequestBody OptionDatabaseRequest request
    ) {
        return ResponseEntity.ok(dbconfigService.updateOption(id, request));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @PatchMapping("/options/{id}/active")
    public ResponseEntity<OptionDatabaseResponse> toggleOptionActive(
            @PathVariable Integer id,
            @RequestParam Boolean isActive
    ) {
        return ResponseEntity.ok(dbconfigService.toggleOptionActive(id, isActive));
    }

    @PreAuthorize("hasRole('ADMIN')")
    @DeleteMapping("/options/{id}")
    public ResponseEntity<Void> deleteOption(@PathVariable Integer id) {
        dbconfigService.deleteOption(id);
        return ResponseEntity.noContent().build();
    }
}
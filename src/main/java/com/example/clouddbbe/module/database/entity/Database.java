package com.example.clouddbbe.module.database.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "`database`")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Database {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "id_type_DB", nullable = false)
    private Integer idTypeDB;

    @Column(name = "version", length = 20, nullable = false)
    private String version;

    @Column(name = "id_user", nullable = false)
    private Integer idUser;

    @Column(name = "name", length = 50, nullable = false)
    private String name;

    @Column(name = "username", length = 100, nullable = false)
    private String username;

    @Column(name = "password", length = 255, nullable = false)
    private String password;

    @Column(name = "container_id", length = 100)
    private String containerId;

    @Column(name = "host", length = 255)
    private String host;

    @Column(name = "port_container")
    private Integer portContainer;

    @Column(name = "cpu")
    private Float cpu;

    @Column(name = "ram")
    private Float ram;

    @Column(name = "used_storage")
    private Float usedStorage;

    @Column(name = "storage")
    private Float storage;

    // Ánh xạ tới Enum DatabaseStatus đã tách riêng
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private DatabaseStatus status;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "deleted_at")
    private LocalDateTime deletedAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        // Nếu status bị null (do client không truyền), gán mặc định là STOPPED
        if (this.status == null) {
            this.status = DatabaseStatus.STOPPED;
        }
        // Tương tự cho usedStorage
        if (this.usedStorage == null) {
            this.usedStorage = 0.0f;
        }
    }
}
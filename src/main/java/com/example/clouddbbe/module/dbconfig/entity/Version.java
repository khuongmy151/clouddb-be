package com.example.clouddbbe.module.dbconfig.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "version",
        uniqueConstraints = @UniqueConstraint(name = "uk_type_version", columnNames = {"id_typeDB", "version_database"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Version {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "id_typeDB", nullable = false)
    private TypeDatabase typeDatabase;

    @Column(name = "version_database", length = 20, nullable = false)
    private String versionDatabase;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = false;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = LocalDateTime.now();
        if (this.isActive == null) {
            this.isActive = false;
        }
    }
}
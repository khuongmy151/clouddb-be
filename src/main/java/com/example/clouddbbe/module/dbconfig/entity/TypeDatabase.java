package com.example.clouddbbe.module.dbconfig.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "type_database",
        uniqueConstraints = @UniqueConstraint(name = "uk_name_port", columnNames = {"name", "port"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class TypeDatabase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @Column(name = "name", length = 50, nullable = false)
    private String name;

    @Column(name = "port", nullable = false)
    private Integer port;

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
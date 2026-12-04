package com.example.clouddbbe.module.dbconfig.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Entity
@Table(name = "option_database",
        uniqueConstraints = @UniqueConstraint(name = "uk_type_name", columnNames = {"id_typeDB", "name"}))
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OptionDatabase {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Integer id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "id_typeDB")
    private TypeDatabase typeDatabase;

    @Column(name = "name", length = 50)
    private String name;

    @Column(name = "cpu")
    private Float cpu;

    @Column(name = "ram")
    private Float ram;

    @Column(name = "storage")
    private Float storage;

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
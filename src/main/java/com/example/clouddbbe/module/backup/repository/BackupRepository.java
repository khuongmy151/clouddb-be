package com.example.clouddbbe.module.backup.repository;

import com.example.clouddbbe.module.backup.entity.Backup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface BackupRepository extends JpaRepository<Backup, Integer> {

    List<Backup> findByIdDBOrderByCreatedAtDesc(Integer idDB);

    List<Backup> findByIdDBAndCreatedAtBefore(Integer idDB, LocalDateTime cutoff);
}
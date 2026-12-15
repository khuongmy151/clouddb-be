package com.example.clouddbbe.module.monitoring.repository;

import com.example.clouddbbe.module.monitoring.entity.ResourcesHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Repository
public interface ResourcesHistoryRepository extends JpaRepository<ResourcesHistory, Integer> {

    @Transactional
    void deleteByCreatedAtBefore(LocalDateTime cutoff);
}
package com.example.clouddbbe.module.database.repository;

import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public interface DatabaseRepository extends JpaRepository<Database, Integer> {

    boolean existsByIdTypeDB(Integer idTypeDB);

    boolean existsByIdTypeDBAndVersion(Integer idTypeDB, String version);

    long countByIdTypeDB(Integer idTypeDB);

    Optional<Database> findByIdAndDeletedAtIsNull(Integer id);

    List<Database> findByIdUserAndDeletedAtIsNullOrderByCreatedAtDesc(Integer idUser);

    boolean existsByIdUserAndNameAndDeletedAtIsNullAndStatusNot(
            Integer idUser,
            String name,
            DatabaseStatus status
    );

    @Query("""
            SELECT d.portContainer FROM Database d
            WHERE d.portContainer IS NOT NULL
              AND d.deletedAt IS NULL
              AND d.status <> com.example.clouddbbe.module.database.entity.DatabaseStatus.FAILED
            """)
    Set<Integer> findAllActivePorts();
}
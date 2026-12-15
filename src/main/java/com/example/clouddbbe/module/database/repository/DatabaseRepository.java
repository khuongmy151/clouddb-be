package com.example.clouddbbe.module.database.repository;

import com.example.clouddbbe.module.database.entity.Database;
import com.example.clouddbbe.module.database.entity.DatabaseStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.query.Param;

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

    long countByDeletedAtIsNull();

    long countByStatusAndDeletedAtIsNull(DatabaseStatus status);

    @Query(
            value = """
                    SELECT
                        d.id AS id,
                        d.name AS name,
                        d.id_type_DB AS idTypeDB,
                        t.name AS engineName,
                        d.version AS version,
                        d.id_user AS idUser,
                        u.username AS ownerUsername,
                        u.fullname AS ownerFullname,
                        u.email AS ownerEmail,
                        d.status AS status,
                        d.cpu AS cpuLimit,
                        d.ram AS ramLimit,
                        d.storage AS storageLimit,
                        d.used_storage AS usedStorage,
                        rh.cpu_usage AS cpuUsage,
                        rh.ram_usage AS ramUsage,
                        rh.created_at AS metricsUpdatedAt,
                        d.created_at AS createdAt
                    FROM `database` d
                    JOIN type_database t ON d.id_type_DB = t.id
                    JOIN `user` u ON d.id_user = u.id
                    LEFT JOIN (
                        SELECT rh1.id_DB, rh1.cpu_usage, rh1.ram_usage, rh1.created_at
                        FROM resources_history rh1
                        INNER JOIN (
                            SELECT id_DB, MAX(id) AS max_id
                            FROM resources_history
                            GROUP BY id_DB
                        ) rh2 ON rh1.id = rh2.max_id
                    ) rh ON rh.id_DB = d.id
                    WHERE d.deleted_at IS NULL
                      AND (:keyword IS NULL OR :keyword = ''
                           OR LOWER(d.name) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(u.username) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(COALESCE(u.fullname, '')) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', :keyword, '%')))
                      AND (:status IS NULL OR d.status = :status)
                      AND (:idTypeDB IS NULL OR d.id_type_DB = :idTypeDB)
                    ORDER BY
                        CASE WHEN :sortBy = 'cpuUsage' AND :sortDir = 'desc'
                             THEN COALESCE(CASE WHEN d.status = 'RUNNING' THEN rh.cpu_usage ELSE 0 END, -1) END DESC,
                        CASE WHEN :sortBy = 'cpuUsage' AND :sortDir = 'asc'
                             THEN COALESCE(CASE WHEN d.status = 'RUNNING' THEN rh.cpu_usage ELSE 0 END, 999999) END ASC,
                        CASE WHEN :sortBy = 'ramUsage' AND :sortDir = 'desc'
                             THEN COALESCE(CASE WHEN d.status = 'RUNNING' THEN rh.ram_usage ELSE 0 END, -1) END DESC,
                        CASE WHEN :sortBy = 'ramUsage' AND :sortDir = 'asc'
                             THEN COALESCE(CASE WHEN d.status = 'RUNNING' THEN rh.ram_usage ELSE 0 END, 999999) END ASC,
                        CASE WHEN :sortBy = 'storageUsage' AND :sortDir = 'desc'
                             THEN CASE WHEN d.storage IS NOT NULL AND d.storage > 0
                                       THEN (COALESCE(d.used_storage, 0) / d.storage) * 100
                                       ELSE -1 END END DESC,
                        CASE WHEN :sortBy = 'storageUsage' AND :sortDir = 'asc'
                             THEN CASE WHEN d.storage IS NOT NULL AND d.storage > 0
                                       THEN (COALESCE(d.used_storage, 0) / d.storage) * 100
                                       ELSE 999999 END END ASC,
                        CASE WHEN :sortBy = 'createdAt' AND :sortDir = 'asc'
                             THEN d.created_at END ASC,
                        d.created_at DESC,
                        d.id DESC
                    """,
            countQuery = """
                    SELECT COUNT(*)
                    FROM `database` d
                    JOIN `user` u ON d.id_user = u.id
                    WHERE d.deleted_at IS NULL
                      AND (:keyword IS NULL OR :keyword = ''
                           OR LOWER(d.name) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(u.username) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(COALESCE(u.fullname, '')) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(COALESCE(u.email, '')) LIKE LOWER(CONCAT('%', :keyword, '%')))
                      AND (:status IS NULL OR d.status = :status)
                      AND (:idTypeDB IS NULL OR d.id_type_DB = :idTypeDB)
                    """,
            nativeQuery = true
    )
    Page<AdminDatabaseProjection> findAllForAdmin(
            @Param("keyword") String keyword,
            @Param("status") String status,
            @Param("idTypeDB") Integer idTypeDB,
            @Param("sortBy") String sortBy,
            @Param("sortDir") String sortDir,
            Pageable pageable
    );

    List<Database> findByIdTypeDBAndStatusAndDeletedAtIsNull(Integer idTypeDB, DatabaseStatus status);

    List<Database> findByIdTypeDBAndDeletedAtIsNull(Integer idTypeDB);

    List<Database> findByStatusAndDeletedAtIsNull(DatabaseStatus status);
}
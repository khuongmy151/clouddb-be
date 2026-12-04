package com.example.clouddbbe.module.dbconfig.repository;

import com.example.clouddbbe.module.dbconfig.entity.Version;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface VersionRepository extends JpaRepository<Version, Integer> {
    List<Version> findByTypeDatabaseIdOrderByCreatedAtDesc(Integer idTypeDB);
    boolean existsByTypeDatabaseIdAndVersionDatabase(Integer idTypeDB, String versionDatabase);
    boolean existsByTypeDatabaseIdAndVersionDatabaseAndIdNot(Integer idTypeDB, String versionDatabase, Integer id);
    Optional<Version> findByTypeDatabaseIdAndVersionDatabase(Integer idTypeDB, String versionDatabase);
    long countByTypeDatabaseId(Integer idTypeDB);
}
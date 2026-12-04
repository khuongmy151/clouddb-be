package com.example.clouddbbe.module.dbconfig.repository;

import com.example.clouddbbe.module.dbconfig.entity.OptionDatabase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OptionDatabaseRepository extends JpaRepository<OptionDatabase, Integer> {
    List<OptionDatabase> findByTypeDatabaseIdOrderByCreatedAtDesc(Integer idTypeDB);
    boolean existsByTypeDatabaseIdAndName(Integer idTypeDB, String name);
    boolean existsByTypeDatabaseIdAndNameAndIdNot(Integer idTypeDB, String name, Integer id);
    long countByTypeDatabaseId(Integer idTypeDB);
}
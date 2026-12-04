package com.example.clouddbbe.module.dbconfig.repository;

import com.example.clouddbbe.module.dbconfig.entity.TypeDatabase;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TypeDatabaseRepository extends JpaRepository<TypeDatabase, Integer> {
    List<TypeDatabase> findAllByOrderByCreatedAtDesc();
    boolean existsByNameAndPort(String name, Integer port);
    boolean existsByNameAndPortAndIdNot(String name, Integer port, Integer id);
    Optional<TypeDatabase> findByNameAndPort(String name, Integer port);
}
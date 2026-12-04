package com.example.clouddbbe.module.database.repository;

import com.example.clouddbbe.module.database.entity.Database;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface DatabaseRepository extends JpaRepository<Database, Integer> {

    // ==================== CÁC HÀM DÀNH CHO MODULE DBCONFIG ====================

    /**
     * Kiểm tra xem có Database nào đang sử dụng loại DB (id_type_DB) này không.
     * Dùng để chặn xóa hoặc đổi port của TypeDatabase.
     */
    boolean existsByIdTypeDB(Integer idTypeDB);

    /**
     * Kiểm tra xem có Database nào đang sử dụng phiên bản (version) cụ thể của loại DB này không.
     * Dùng để chặn xóa Version.
     * Lưu ý: Bảng database lưu version dạng chuỗi (String).
     */
    boolean existsByIdTypeDBAndVersion(Integer idTypeDB, String version);

    // ==================== Module database ====================
    long countByIdTypeDB(Integer idTypeDB);

}
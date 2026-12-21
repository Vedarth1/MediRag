package com.medirag.health.repository;

import com.medirag.health.entity.SleepLog;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDate;
import java.util.List;

public interface SleepLogRepository extends JpaRepository<SleepLog, Long> {
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from SleepLog e where e.userId = :owner")
    int deleteByUserId(@org.springframework.data.repository.query.Param("owner") Long userId);
    List<SleepLog> findByUserIdOrderByDateDescIdDesc(Long userId, org.springframework.data.domain.Pageable pageable);

    // Date range query — Spring Data parses this method name automatically
    List<SleepLog> findByUserIdAndDateBetweenOrderByDateAscIdAsc(
            Long userId, LocalDate from, LocalDate to, org.springframework.data.domain.Pageable pageable);
}
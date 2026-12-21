package com.medirag.health.repository;

import com.medirag.health.entity.HealthProfile;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.Optional;

public interface HealthProfileRepository extends JpaRepository<HealthProfile, Long> {
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from HealthProfile e where e.userId = :owner")
    int deleteByUserId(@org.springframework.data.repository.query.Param("owner") Long userId);
    Optional<HealthProfile> findByUserId(Long userId);
}
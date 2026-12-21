package com.medirag.health.repository;

import com.medirag.health.entity.MealPlan;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface MealPlanRepository extends JpaRepository<MealPlan, Long> {
    @org.springframework.data.jpa.repository.Modifying
    @org.springframework.data.jpa.repository.Query("delete from MealPlan e where e.userId = :owner")
    int deleteByUserId(@org.springframework.data.repository.query.Param("owner") Long userId);
    List<MealPlan> findByUserIdOrderByDateDescIdDesc(Long userId, org.springframework.data.domain.Pageable pageable);
}
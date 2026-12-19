package com.medirag.diagnostic_service.repository;
import com.medirag.diagnostic_service.entity.WorkspaceDailyUsage;
import org.springframework.data.jpa.repository.JpaRepository;
public interface WorkspaceDailyUsageRepository extends JpaRepository<WorkspaceDailyUsage,String> {}

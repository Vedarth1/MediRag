package com.medirag.mental_health_service.repository;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import com.medirag.mental_health_service.entity.Resource;

public interface ResourceRepository extends JpaRepository<Resource, Long> {
    List<Resource> findByCategory(String category, org.springframework.data.domain.Pageable pageable);
    List<Resource> findAllByOrderByIdAsc(org.springframework.data.domain.Pageable pageable);
}
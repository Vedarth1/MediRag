package com.medirag.appointment.repository;

import com.medirag.appointment.entity.Doctor;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface DoctorRepository extends JpaRepository<Doctor, Long> {
    List<Doctor> findBySpecializationIgnoreCaseOrderByIdAsc(String specialization, org.springframework.data.domain.Pageable pageable);
    List<Doctor> findByAvailableTrueOrderByIdAsc(org.springframework.data.domain.Pageable pageable);
    Optional<Doctor> findByEmail(String email);
    boolean existsByEmail(String email);
}
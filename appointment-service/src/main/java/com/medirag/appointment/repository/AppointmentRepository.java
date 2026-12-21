package com.medirag.appointment.repository;

import com.medirag.appointment.entity.Appointment;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AppointmentRepository extends JpaRepository<Appointment, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Appointment a where a.id = :id")
    Optional<Appointment> findByIdForUpdate(@Param("id") Long id);

    Optional<Appointment> findBySlotIdAndStatus(Long slotId, Appointment.Status status);
    boolean existsBySlotId(Long slotId);

    @Query("select a from Appointment a join fetch a.doctor join fetch a.slot where a.patientId = :owner order by a.bookedAt desc, a.id desc")
    List<Appointment> findPatientAppointments(@Param("owner") Long owner, org.springframework.data.domain.Pageable pageable);
}
package com.medirag.appointment.repository;

import com.medirag.appointment.entity.TimeSlot;

import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;

public interface TimeSlotRepository extends JpaRepository<TimeSlot, Long> {
    @Query("select t from TimeSlot t join fetch t.doctor where t.doctor.id = :doctor and t.isBooked = false and t.slotTime >= :now order by t.slotTime,t.id")
    List<TimeSlot> findAvailable(@Param("doctor") Long doctorId, @Param("now") java.time.LocalDateTime now,
                                 org.springframework.data.domain.Pageable pageable);
    @Lock(LockModeType.PESSIMISTIC_WRITE)              //Optimistic Locking vs Pessimistic locking
    @Query("""
        SELECT t
        FROM TimeSlot t
        WHERE t.id = :slotId
    """)
    Optional<TimeSlot> findByIdForUpdate(@Param("slotId") Long slotId);
}
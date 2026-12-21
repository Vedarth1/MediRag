package com.medirag.appointment.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "time_slots", schema = "appointment", indexes =
        @Index(name = "idx_slots_doctor_time", columnList = "doctor_id,is_booked,slot_time,id"),
        uniqueConstraints = @UniqueConstraint(name = "uq_slots_doctor_time", columnNames = {"doctor_id","slot_time"}))
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TimeSlot {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "doctor_id", nullable = false)
    private Doctor doctor;

    @Column(nullable = false)
    private LocalDateTime slotTime;

    @Column(nullable = false)
    @Builder.Default
    private Boolean isBooked = false;
}
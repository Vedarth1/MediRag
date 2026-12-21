package com.medirag.appointment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.appointment.dto.BookingRequest;
import com.medirag.appointment.entity.*;
import com.medirag.appointment.repository.*;
import com.medirag.appointment.security.JwtUtil;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.domain.PageRequest;
import java.time.LocalDateTime;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AppointmentEfficiencyTest {
    @Test void redisOutageDoesNotPreventPublicDirectoryRead() {
        var doctors=mock(DoctorRepository.class);
        var redis=mock(StringRedisTemplate.class);
        when(redis.opsForValue()).thenThrow(new IllegalStateException("Fixture outage"));
        when(doctors.findByAvailableTrueOrderByIdAsc(PageRequest.of(0,50))).thenReturn(List.of(
                Doctor.builder().id(1L).name("Synthetic doctor").specialization("test").email("fixture@example.test").build()));
        var service=new AppointmentService(doctors,mock(TimeSlotRepository.class),mock(AppointmentRepository.class),redis,
                mock(EmailService.class),mock(JwtUtil.class),new ObjectMapper());
        assertEquals(1,service.getDoctors(null,0,50).size());
        verify(doctors).findByAvailableTrueOrderByIdAsc(PageRequest.of(0,50));
    }

    @Test void repeatedBookingReturnsOriginalWithoutNewWriteOrEmail() {
        var slots=mock(TimeSlotRepository.class);var appointments=mock(AppointmentRepository.class);
        var jwt=mock(JwtUtil.class);var email=mock(EmailService.class);
        when(jwt.extractUserId("fixture")).thenReturn(7L);
        var doctor=Doctor.builder().id(3L).name("Synthetic doctor").specialization("test").build();
        var slot=TimeSlot.builder().id(5L).doctor(doctor).slotTime(LocalDateTime.now().plusDays(1)).isBooked(true).build();
        var previous=Appointment.builder().id(10L).doctor(doctor).slot(slot).patientId(7L).status(Appointment.Status.CONFIRMED).build();
        when(slots.findByIdForUpdate(5L)).thenReturn(Optional.of(slot));
        when(appointments.findBySlotIdAndStatus(5L,Appointment.Status.CONFIRMED)).thenReturn(Optional.of(previous));
        var service=new AppointmentService(mock(DoctorRepository.class),slots,appointments,mock(StringRedisTemplate.class),email,jwt,new ObjectMapper());
        BookingRequest request=new BookingRequest();request.setDoctorId(3L);request.setSlotId(5L);
        assertEquals(10L,service.bookAppointment(request,"Bearer fixture").getId());
        verify(appointments,never()).save(any());verifyNoInteractions(email);
    }
}

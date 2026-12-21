package com.medirag.appointment.repository;

import com.medirag.appointment.entity.*;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.data.domain.PageRequest;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties="spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named="MEDIRAG_DB_REVIEW_TEST",matches="true")
class AppointmentQueryIntegrationTest {
    @Autowired EntityManager em;
    @Autowired AppointmentRepository appointments;
    @Autowired TimeSlotRepository slots;

    @Test void paginatedAppointmentsFetchDoctorAndSlotInOneStatement() {
        Doctor doctor=Doctor.builder().name("Synthetic").specialization("test").email("repository-fixture@example.test").build();
        em.persist(doctor);
        for(int i=0;i<3;i++){
            TimeSlot slot=TimeSlot.builder().doctor(doctor).slotTime(LocalDateTime.now().plusDays(i+1)).isBooked(true).build();
            em.persist(slot);
            em.persist(Appointment.builder().doctor(doctor).slot(slot).patientId(101L).patientEmail("fixture@example.test").build());
        }
        em.flush();em.clear();
        var stats=em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();stats.clear();
        var page=appointments.findPatientAppointments(101L,PageRequest.of(0,2));
        assertEquals(2,page.size());
        for(var item:page){assertEquals("Synthetic",item.getDoctor().getName());assertNotNull(item.getSlot().getSlotTime());}
        assertEquals(1,stats.getPrepareStatementCount());
        assertTrue(appointments.findPatientAppointments(102L,PageRequest.of(0,2)).isEmpty());
        assertTrue(slots.findAvailable(doctor.getId(),LocalDateTime.now(),PageRequest.of(0,10)).isEmpty());
    }
}

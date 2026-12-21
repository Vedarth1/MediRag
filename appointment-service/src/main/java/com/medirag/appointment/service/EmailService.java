package com.medirag.appointment.service;

import com.medirag.appointment.dto.AppointmentResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailService {

    
    private final JavaMailSender mailSender;

    // @Async means this runs in a separate thread — caller doesn't wait
    @Async("appointmentEmailExecutor")
    public void sendBookingConfirmation(AppointmentResponse appointment) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(appointment.getPatientEmail());
            message.setSubject("Appointment Confirmed — MediRAG");
            message.setText(buildConfirmationText(appointment));
            mailSender.send(message);
            log.info("Booking confirmation sent");
        } catch (Exception e) {
            // Never let email failure break the booking
            log.error("Booking confirmation delivery failed");
        }
    }

    @Async("appointmentEmailExecutor")
    public void sendCancellationNotice(AppointmentResponse appointment) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(appointment.getPatientEmail());
            message.setSubject("Appointment Cancelled — MediRAG");
            message.setText("Your appointment with Dr. " + appointment.getDoctorName()
                    + " on " + appointment.getSlotTime()
                    + " has been cancelled.");
            mailSender.send(message);
        } catch (Exception e) {
            log.error("Cancellation delivery failed");
        }
    }

    private String buildConfirmationText(AppointmentResponse appointment) {
        return String.format("""
                Dear Patient,
                
                Your appointment has been confirmed.
                
                Doctor      : Dr. %s
                Specialization : %s
                Date & Time : %s
                Status      : %s
                
                Please arrive 10 minutes early.
                
                — MediRAG Team
                """,
                appointment.getDoctorName(),
                appointment.getSpecialization(),
                appointment.getSlotTime(),
                appointment.getStatus()
        );
    }
}
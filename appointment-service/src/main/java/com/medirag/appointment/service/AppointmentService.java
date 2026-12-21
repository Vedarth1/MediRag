package com.medirag.appointment.service;

import com.medirag.appointment.dto.*;
import com.medirag.appointment.entity.*;
import com.medirag.appointment.repository.*;
import com.medirag.appointment.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class AppointmentService {

    private final DoctorRepository doctorRepository;
    private final TimeSlotRepository timeSlotRepository;
    private final AppointmentRepository appointmentRepository;
    private final StringRedisTemplate redisTemplate;
    private final EmailService emailService;
    private final JwtUtil jwtUtil;
    private final ObjectMapper objectMapper;

    @Value("${cache.ttl-minutes:10}")
    private long cacheTtlMinutes;
    private static final String DIRECTORY_VERSION = "appointment:doctor-directory:v2:version";
    private static final String DIRECTORY_PREFIX = "appointment:doctor-directory:v2:";

    @Transactional
    public DoctorResponse registerDoctor(DoctorProfileRequest request, String authHeader) {
        String token = authHeader.replace("Bearer ", "");
        String role  = jwtUtil.extractRole(token);
        String email = jwtUtil.extractEmail(token);

        // Only DOCTOR role can register a doctor profile
        if (!"DOCTOR".equals(role)) {
            throw new RuntimeException("Only users with DOCTOR role can register a doctor profile");
        }

        // Prevent duplicate doctor profiles
        if (doctorRepository.existsByEmail(email)) {
            throw new RuntimeException("Doctor profile already exists for this account");
        }

        Doctor doctor = Doctor.builder()
                .name(request.getName())
                .specialization(request.getSpecialization())
                .email(email)
                .phone(request.getPhone())
                .available(true)
                .build();

        Doctor saved = doctorRepository.save(doctor);

        // Only a doctor directory mutation changes the cached directory, and only after commit.
        afterCommit(this::invalidateDirectory);

        return toDoctorResponse(saved);
    }

    // ── Get doctors with Redis Cache-Aside pattern ──────────────────────────

    public List<DoctorResponse> getDoctors(String specialization, int page, int size) {
        var paging = pageRequest(page,size);
        // One public cached default page. Arbitrary filter strings never create Redis keys.
        String cacheKey = null;
        if (specialization == null && page == 0 && size == 50) {
            try {
                String generation = redisTemplate.opsForValue().get(DIRECTORY_VERSION);
                cacheKey = DIRECTORY_PREFIX + (generation == null ? "0" : generation);
                String cached = redisTemplate.opsForValue().get(cacheKey);
                if (cached != null) return objectMapper.readValue(cached,
                        objectMapper.getTypeFactory().constructCollectionType(List.class,DoctorResponse.class));
            } catch (Exception ignored) { /* A Redis outage does not prevent a directory read. */ }
        }
        List<Doctor> doctors = specialization == null ? doctorRepository.findByAvailableTrueOrderByIdAsc(paging)
                : doctorRepository.findBySpecializationIgnoreCaseOrderByIdAsc(specialization,paging);
        List<DoctorResponse> response = doctors.stream().map(this::toDoctorResponse).toList();
        if (cacheKey != null) {
            try { redisTemplate.opsForValue().set(cacheKey,objectMapper.writeValueAsString(response),cacheTtlMinutes,TimeUnit.MINUTES); }
            catch (Exception ignored) {}
        }
        return response;
    }

    @Transactional(readOnly = true)
    public List<TimeSlotResponse> getAvailableSlots(Long doctorId, int page, int size) {
        return timeSlotRepository.findAvailable(doctorId,java.time.LocalDateTime.now(),pageRequest(page,size))
                .stream().map(slot -> TimeSlotResponse.builder().id(slot.getId()).doctorId(slot.getDoctor().getId())
                        .doctorName(slot.getDoctor().getName()).slotTime(slot.getSlotTime()).isBooked(slot.getIsBooked()).build()).toList();
    }

    private org.springframework.data.domain.PageRequest pageRequest(int page,int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100)
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST);
        return org.springframework.data.domain.PageRequest.of(page,size);
    }

    // ── Book an appointment ─────────────────────────────────────────────────

    @Transactional   // if anything fails, the whole operation rolls back
    public AppointmentResponse bookAppointment(BookingRequest request, String authHeader) {

        // 1. Extract patient info from JWT
        String token = authHeader.replace("Bearer ", "");
        Long patientId = jwtUtil.extractUserId(token);
        String patientEmail = jwtUtil.extractEmail(token);

        // 2. Find and validate the slot
        // 2. LOCK SLOT ROW
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(request.getSlotId())
                .orElseThrow(() -> new RuntimeException("Slot not found"));
        
        // 3. Validate slot
        if (!slot.getDoctor().getId().equals(request.getDoctorId())) {
            throw new IllegalArgumentException("Slot does not belong to the specified doctor");
        }
        if (slot.getIsBooked()) {
            // A repeated request from the same patient for the same booking returns its original result.
            var existing = appointmentRepository.findBySlotIdAndStatus(slot.getId(),Appointment.Status.CONFIRMED);
            if (existing.isPresent() && existing.get().getPatientId().equals(patientId)
                    && java.util.Objects.equals(existing.get().getNotes(),request.getNotes()))
                return toAppointmentResponse(existing.get());
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Slot is already booked");
        }

        if (slot.getSlotTime().isBefore(java.time.LocalDateTime.now())) {
            throw new IllegalArgumentException("Slot has expired");
        }

        // Mark the slot as booked
        slot.setIsBooked(true);
        timeSlotRepository.save(slot);

        // 4. Create the appointment record
        Appointment appointment = Appointment.builder()
                .patientId(patientId)
                .patientEmail(patientEmail)
                .doctor(slot.getDoctor())
                .slot(slot)
                .notes(request.getNotes())
                .build();

        Appointment saved = appointmentRepository.save(appointment);

        // 6. Send confirmation email asynchronously (non-blocking)
        AppointmentResponse response = toAppointmentResponse(saved);
        afterCommit(() -> emailService.sendBookingConfirmation(response));
        return response;
    }

    // ── Get patient's appointments ──────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<AppointmentResponse> getMyAppointments(String authHeader, int page, int size) {
        String token = authHeader.replace("Bearer ", "");
        Long patientId = jwtUtil.extractUserId(token);
        return appointmentRepository.findPatientAppointments(patientId,pageRequest(page,size))
                .stream()
                .map(this::toAppointmentResponse)
                .collect(Collectors.toList());
    }

    // ── Cancel appointment ──────────────────────────────────────────────────

    @Transactional
    public AppointmentResponse cancelAppointment(Long appointmentId, String authHeader) {
        String token = authHeader.replace("Bearer ", "");
        Long patientId = jwtUtil.extractUserId(token);

        Appointment appointment = appointmentRepository.findByIdForUpdate(appointmentId)
                .orElseThrow(() -> new RuntimeException("Appointment not found"));

        // Patients can only cancel their own appointments
        if (!appointment.getPatientId().equals(patientId)) {
            throw new RuntimeException("Not authorised to cancel this appointment");
        }

        if (appointment.getStatus() == Appointment.Status.CANCELLED) {
            return toAppointmentResponse(appointment);
        }

        // Free up the slot again
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(appointment.getSlot().getId())
                .orElseThrow();
        slot.setIsBooked(false);

        appointment.setStatus(Appointment.Status.CANCELLED);
        Appointment saved = appointmentRepository.save(appointment);

        AppointmentResponse response = toAppointmentResponse(saved);
        afterCommit(() -> emailService.sendCancellationNotice(response));
        return response;
    }

    // ── Create Appointment Slot by doctor ──────────────────────────────────────────────────

    @Transactional
    public SlotResponse createSlot(CreateSlotRequest request, String authHeader) {

        String token = authHeader.replace("Bearer ", "");

        String role = jwtUtil.extractRole(token);
        String doctorEmail = jwtUtil.extractEmail(token);

        if (!"DOCTOR".equals(role)) {
            throw new RuntimeException("Only doctors can create slots");
        }

        Doctor doctor = doctorRepository.findByEmail(doctorEmail)
                .orElseThrow(() -> new RuntimeException("Doctor not found"));

        if (request.getSlotTime().isBefore(java.time.LocalDateTime.now()))
            throw new IllegalArgumentException("Slot must be in the future");
        TimeSlot slot = TimeSlot.builder()
                .doctor(doctor)
                .slotTime(request.getSlotTime())
                .isBooked(false)
                .build();

        TimeSlot saved = timeSlotRepository.saveAndFlush(slot);

        return SlotResponse.builder()
                .id(saved.getId())
                .slotTime(saved.getSlotTime())
                .isBooked(saved.getIsBooked())
                .build();
    }
    
    // ── Delete Appointment Slot by doctor ──────────────────────────────────────────────────

    @Transactional
    public void deleteSlot(Long slotId, String authHeader) {

        String token = authHeader.replace("Bearer ", "");

        String role = jwtUtil.extractRole(token);
        String doctorEmail = jwtUtil.extractEmail(token);

        if (!"DOCTOR".equals(role)) {
            throw new RuntimeException("Only doctors can delete slots");
        }

        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new RuntimeException("Slot not found"));

        if (!slot.getDoctor().getEmail().equals(doctorEmail)) {
            throw new RuntimeException("You can delete only your slots");
        }

        if (slot.getIsBooked()) {
            throw new RuntimeException("Cannot delete a booked slot");
        }

        if (appointmentRepository.existsBySlotId(slotId))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Slot has appointment history");
        timeSlotRepository.delete(slot);
    }

    // ── Update Appointment Slot by doctor ──────────────────────────────────────────────────

    @Transactional
    public SlotResponse updateSlot(Long slotId, CreateSlotRequest request, String authHeader) {

        String token = authHeader.replace("Bearer ", "");

        String role = jwtUtil.extractRole(token);
        String doctorEmail = jwtUtil.extractEmail(token);

        // 🔐 Only doctor allowed
        if (!"DOCTOR".equals(role)) {
            throw new RuntimeException("Only doctors can update slots");
        }

        // 📌 Fetch slot
        TimeSlot slot = timeSlotRepository.findByIdForUpdate(slotId)
                .orElseThrow(() -> new RuntimeException("Slot not found"));

        // 🔐 Ensure doctor owns this slot
        if (!slot.getDoctor().getEmail().equals(doctorEmail)) {
            throw new RuntimeException("You can update only your slots");
        }

        // ❌ Prevent updating booked slot
        if (slot.getIsBooked()) {
            throw new RuntimeException("Cannot update a booked slot");
        }

        if (appointmentRepository.existsBySlotId(slotId))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Slot has appointment history");
        // Update slot time
        if (request.getSlotTime().isBefore(java.time.LocalDateTime.now())) throw new IllegalArgumentException("Slot must be in the future");
        slot.setSlotTime(request.getSlotTime());

        TimeSlot updated = timeSlotRepository.saveAndFlush(slot);

        return SlotResponse.builder()
                .id(updated.getId())
                .slotTime(updated.getSlotTime())
                .isBooked(updated.getIsBooked())
                .build();
    }

    private void afterCommit(Runnable action) {
        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() {
                        try { action.run(); }
                        catch (RuntimeException ex) { org.slf4j.LoggerFactory.getLogger(AppointmentService.class).warn("Post-commit action unavailable"); }
                    }
                });
    }

    // ── Cache invalidation ──────────────────────────────────────────────────

    private void invalidateDirectory() {
        redisTemplate.opsForValue().increment(DIRECTORY_VERSION);
    }

    // ── Mappers ─────────────────────────────────────────────────────────────

    private DoctorResponse toDoctorResponse(Doctor d) {
        return DoctorResponse.builder()
                .id(d.getId())
                .name(d.getName())
                .specialization(d.getSpecialization())
                .email(d.getEmail())
                .phone(d.getPhone())
                .available(d.getAvailable())
                .build();
    }

    private AppointmentResponse toAppointmentResponse(Appointment a) {
        return AppointmentResponse.builder()
                .id(a.getId())
                .patientId(a.getPatientId())
                .patientEmail(a.getPatientEmail())
                .doctorName(a.getDoctor().getName())
                .specialization(a.getDoctor().getSpecialization())
                .slotTime(a.getSlot().getSlotTime())
                .status(a.getStatus().name())
                .bookedAt(a.getBookedAt())
                .build();
    }
}
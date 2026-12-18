package com.medirag.appointment.dto;

import lombok.Data;

@Data
public class DoctorProfileRequest {
    @jakarta.validation.constraints.NotBlank
    @jakarta.validation.constraints.Size(max = 100)
    private String name;
    @jakarta.validation.constraints.NotBlank
    @jakarta.validation.constraints.Size(max = 100)
    private String specialization;
    @jakarta.validation.constraints.Size(max = 32)
    private String phone;
}
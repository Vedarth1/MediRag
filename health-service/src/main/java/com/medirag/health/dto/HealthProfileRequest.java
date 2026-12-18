package com.medirag.health.dto;

import lombok.Data;

@Data
public class HealthProfileRequest {
    @jakarta.validation.constraints.DecimalMin("30.0")
    @jakarta.validation.constraints.DecimalMax("300.0")
    private Double heightCm;
    @jakarta.validation.constraints.DecimalMin("1.0")
    @jakarta.validation.constraints.DecimalMax("500.0")
    private Double weightKg;
    @jakarta.validation.constraints.Size(max = 20)
    private String bloodType;
    @jakarta.validation.constraints.Size(max = 1000)
    private String allergies;
    @jakarta.validation.constraints.Size(max = 1000)
    private String conditions;
}
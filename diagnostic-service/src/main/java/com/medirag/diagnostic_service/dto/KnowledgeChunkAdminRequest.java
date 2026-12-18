package com.medirag.diagnostic_service.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class KnowledgeChunkAdminRequest {

    @NotBlank
    @Size(max = 2048)
    @Pattern(regexp = "https://[^\\s]+")
    private String sourceUrl;

    @NotBlank(message = "sourceTitle is required")
    @Size(max = 255)
    private String sourceTitle;       // e.g. "Radiology Reference Guide - Chest"

    @NotBlank(message = "sourceType is required — one of: DISEASE, SYMPTOM, " +
                        "RADIOLOGY_FINDING, DIFFERENTIAL_DIAGNOSIS, " +
                        "TREATMENT_GUIDELINE, REFERENCE_DOCUMENT")
    @Pattern(regexp = "(?i)DISEASE|SYMPTOM|RADIOLOGY_FINDING|DIFFERENTIAL_DIAGNOSIS|TREATMENT_GUIDELINE|REFERENCE_DOCUMENT")
    private String sourceType;

    @Size(max = 100)
    private String conditionTag;      // optional — e.g. "cardiomegaly"

    @NotBlank(message = "content is required")
    @Size(max = 24000)
    private String content;           // full raw text of the reference document
}
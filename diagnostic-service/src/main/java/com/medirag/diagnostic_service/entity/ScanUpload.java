package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "scan_uploads", schema = "diagnostic", indexes = {
    @Index(name = "idx_scan_patient_uploaded", columnList = "patient_id,uploaded_at"),
    @Index(name = "idx_scan_status_uploaded", columnList = "status,uploaded_at"),
    @Index(name = "idx_scan_owner_status", columnList = "patient_id,status,uploaded_at"),
    @Index(name = "idx_scan_status_lease", columnList = "status,analysis_started_at"),
    @Index(name = "idx_scan_owner_hash_type", columnList = "patient_id,content_sha256,scan_type", unique = true)
})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ScanUpload implements com.medirag.diagnostic_service.dto.ScanMetadata {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long patientId;

    @Column(nullable = false)
    private String patientEmail;

    @Column(nullable = false)
    private String fileName;

    // Full MinIO object path — e.g. xrays/42/uuid-chest.jpg
    @Column(nullable = false)
    private String fileUrl;

    @Column(nullable = false)
    private String contentType;   // image/jpeg, image/png, application/pdf

    private Long fileSizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ScanType scanType = ScanType.XRAY;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private ScanStatus status = ScanStatus.UPLOADED;

    // One scan has one report (generated after analysis)
    @OneToOne(mappedBy = "scan", cascade = CascadeType.ALL, fetch = FetchType.LAZY)
    private DiagnosticReport report;

    @Column(nullable = false, updatable = false)
    private LocalDateTime uploadedAt;

    private LocalDateTime analysisStartedAt;

    @Column(length = 64)
    private String contentSha256;

    @Column(length = 36)
    private String analysisToken;

    // Nullable for uploads created before the lifecycle upgrade.
    private Integer analysisAttempts;

    @Column(length = 40)
    private String failureCode;

    private Integer indexVersion;
    private Integer indexedChunks;
    @Column(length=24)
    private String extractionState;
    @Column(columnDefinition="text")
    private String pageManifest;
    private LocalDateTime deletionRetryAt;
    private Integer deletionAttempts;

    @Column(length = 10)
    private String pipeline;   // "IMAGE" or "REPORT"

    @PrePersist
    protected void onCreate() {
        uploadedAt = LocalDateTime.now();
    }

    public enum ScanType {
        XRAY, MRI, CT_SCAN, ULTRASOUND
    }

    public enum ScanStatus {
        UPLOADED,    // file stored in MinIO
        ANALYSING,   // AI is processing
        COMPLETED,   // report generated
        FAILED,      // analysis failed
        DELETE_PENDING // owner requested removal
    }
}
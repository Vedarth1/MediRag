package com.medirag.diagnostic_service.dto;

import lombok.*;
import java.time.LocalDateTime;

@Data @Builder @NoArgsConstructor @AllArgsConstructor
public class ScanUploadResponse {
    private Long id;
    private String fileName;
    private String scanType;
    private String status;
    private LocalDateTime uploadedAt;
    private boolean reportReady;
    private String contentType;
    private Long fileSizeBytes;
    private String pipeline;
    private LocalDateTime analysisStartedAt;
    private int analysisAttempts;
    private String failureCode;
    private boolean retryable;
    private boolean duplicate;
    private Integer indexedChunks;
    private String extractionState;
    private String pageManifest;
}
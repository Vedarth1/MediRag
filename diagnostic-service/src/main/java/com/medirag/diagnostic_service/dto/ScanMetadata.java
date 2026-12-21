package com.medirag.diagnostic_service.dto;

import com.medirag.diagnostic_service.entity.ScanUpload;
import java.time.LocalDateTime;

/** Read shape for document lists and status, without object references, reports, or private content. */
public interface ScanMetadata {
    Long getId();
    String getFileName();
    ScanUpload.ScanType getScanType();
    ScanUpload.ScanStatus getStatus();
    LocalDateTime getUploadedAt();
    String getContentType();
    Long getFileSizeBytes();
    String getPipeline();
    LocalDateTime getAnalysisStartedAt();
    Integer getAnalysisAttempts();
    String getFailureCode();
    Integer getIndexedChunks();
    String getExtractionState();
    String getPageManifest();

    default int attempts() { return getAnalysisAttempts() == null ? 0 : getAnalysisAttempts(); }
}

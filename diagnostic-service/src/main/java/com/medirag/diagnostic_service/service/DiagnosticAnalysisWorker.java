package com.medirag.diagnostic_service.service;

import com.medirag.diagnostic_service.entity.DiagnosticReport;
import com.medirag.diagnostic_service.entity.ScanUpload;
import com.medirag.diagnostic_service.repository.DiagnosticReportRepository;
import com.medirag.diagnostic_service.repository.ScanUploadRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import static com.medirag.diagnostic_service.entity.ScanUpload.ScanStatus.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class DiagnosticAnalysisWorker {
    private final ScanUploadRepository scans;
    private final DiagnosticReportRepository reports;
    private final MinioService storage;
    private final AIAnalysisService analysis;
    private final ReportTextExtractionService extraction;
    private final DocumentChunkingService chunking;
    private final PdfReportService pdf;
    private final TransactionTemplate transaction;

    @Scheduled(fixedDelayString = "${rag.job-poll-ms:1000}")
    public void processQueue() {
        transaction.executeWithoutResult(status -> scans.failStale(ANALYSING, FAILED, LocalDateTime.now().minusMinutes(30)));
        List<ScanUpload> pending = scans.findByStatusOrderByUploadedAtAsc(UPLOADED, PageRequest.of(0, 5));
        for (ScanUpload scan : pending) {
            String token = UUID.randomUUID().toString();
            Boolean claimed = transaction.execute(status -> scans.claim(scan.getId(), UPLOADED, ANALYSING,
                    LocalDateTime.now(), token, DiagnosticService.MAX_ATTEMPTS) == 1);
            if (Boolean.TRUE.equals(claimed)) process(scan, token);
        }
        for (ScanUpload scan : scans.findByStatusOrderByUploadedAtAsc(DELETE_PENDING, PageRequest.of(0, 5))) {
            remove(scan.getId());
        }
    }

    void process(ScanUpload scan, String token) {
        Long id = scan.getId();
        try {
            DiagnosticReport report;
            if ("REPORT".equals(scan.getPipeline())) {
                try (var stream = storage.getFileStream(scan.getFileUrl())) {
                    String text = extraction.extractText(stream, scan.getContentType(), scan.getFileName(), scan.getFileSizeBytes());
                    report = analysis.analyseReport(scan, chunking.chunk(text), text);
                }
            } else {
                report = analysis.analyseXray(scan);
            }
            // Keep the provider request outside the database transaction. The row is claimed exactly once.
            transaction.executeWithoutResult(status -> {
                ScanUpload active = scans.lockById(id).orElseThrow();
                if (active.getStatus() != ANALYSING || !token.equals(active.getAnalysisToken())) return;
                report.setScan(active);
                DiagnosticReport saved = reports.saveAndFlush(report);
                saved.setReportPdfUrl(pdf.generateAndUpload(saved, active));
                active.setReport(saved);
                active.setStatus(COMPLETED);
                active.setAnalysisToken(null);
                active.setFailureCode(null);
            });
            log.info("Diagnostic analysis processed");
        } catch (Exception ex) {
            String code = ex instanceof ReportTextExtractionService.ReportExtractionException extractionError && !extractionError.isRetryable()
                    ? "INVALID_DOCUMENT" : "PROCESSING_FAILED";
            transaction.executeWithoutResult(status -> scans.failClaim(id, ANALYSING, FAILED, token, code));
            log.error("Diagnostic analysis failed");
        }
    }

    private void remove(Long id) {
        try {
            transaction.executeWithoutResult(status -> {
                ScanUpload scan = scans.lockById(id).orElse(null);
                if (scan == null || scan.getStatus() != DELETE_PENDING) return;
                if (scan.getReport() != null) pdf.deleteReport(scan.getReport().getReportPdfUrl());
                storage.deleteScan(scan.getFileUrl());
                scans.delete(scan);
            });
            log.info("Diagnostic deletion processed");
        } catch (RuntimeException ex) {
            // The row remains DELETE_PENDING and the idempotent object delete can be retried.
            log.error("Diagnostic deletion failed; will retry");
        }
    }
}

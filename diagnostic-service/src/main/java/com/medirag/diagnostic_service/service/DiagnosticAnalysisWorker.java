package com.medirag.diagnostic_service.service;

import com.medirag.diagnostic_service.entity.DiagnosticReport;
import com.medirag.diagnostic_service.entity.ScanUpload;
import com.medirag.diagnostic_service.entity.PrivateDocumentChunk;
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
    private final ReportTextExtractionService extraction;
    private final PdfReportService pdf;
    private final TransactionTemplate transaction;
    private final PrivateDocumentIndex index;
    private final WorkspaceAdmission admission;
    @org.springframework.beans.factory.annotation.Value("${workspace.max-active-ingestions:1}")
    private int maxActiveIngestions = 1;

    @Scheduled(fixedDelayString = "${rag.job-poll-ms:1000}")
    public void processQueue() {
        transaction.executeWithoutResult(status -> scans.failStale(ANALYSING, FAILED, LocalDateTime.now().minusMinutes(30)));
        List<ScanUpload> pending = scans.findByStatusOrderByUploadedAtAsc(UPLOADED, PageRequest.of(0, 5));
        for (ScanUpload scan : pending) {
            String token = UUID.randomUUID().toString();
            Boolean claimed = transaction.execute(status -> {
                admission.lock(scan.getPatientId());
                if (scans.countByPatientIdAndStatusIn(scan.getPatientId(), List.of(ANALYSING)) >= maxActiveIngestions)
                    return false;
                return scans.claim(scan.getId(), UPLOADED, ANALYSING, LocalDateTime.now(), token,
                        DiagnosticService.MAX_ATTEMPTS) == 1;
            });
            if (Boolean.TRUE.equals(claimed)) process(scan, token);
        }
        for (ScanUpload scan : scans.findByStatusOrderByUploadedAtAsc(DELETE_PENDING, PageRequest.of(0, 5))) {
            remove(scan.getId());
        }
    }

    void process(ScanUpload scan, String token) {
        Long id = scan.getId();
        try {
            List<ReportTextExtractionService.ReportPage> pages;
            try (var stream = storage.getFileStream(scan.getFileUrl())) {
                pages = "REPORT".equals(scan.getPipeline())
                        ? extraction.extractPages(stream, scan.getContentType())
                        : extraction.extractImage(stream);
            }
            List<PrivateDocumentChunk> chunks = index.prepare(scan, pages);
            DiagnosticReport report = DiagnosticReport.builder().scan(scan)
                    .summary("Document processing completed. Use the original file and cited excerpts for information. AI image observations require human review.").build();
            finish(scan, token, report, pages, chunks);
            log.info("Diagnostic analysis processed");
        } catch (Exception ex) {
            String code = ex instanceof ReportTextExtractionService.ReportExtractionException extractionError && !extractionError.isRetryable()
                    ? "INVALID_DOCUMENT" : "PROCESSING_FAILED";
            transaction.executeWithoutResult(status -> scans.failClaim(id, ANALYSING, FAILED, token, code));
            log.error("Diagnostic analysis failed");
        }
    }

    private void finish(ScanUpload scan, String token, DiagnosticReport report,
                        List<ReportTextExtractionService.ReportPage> pages, List<PrivateDocumentChunk> chunks) {
        transaction.executeWithoutResult(status -> {
            ScanUpload active = scans.lockById(scan.getId()).orElseThrow();
            if (active.getStatus() != ANALYSING || !token.equals(active.getAnalysisToken())) return;
            index.store(active, chunks);
            long readable = pages.stream().filter(page -> !page.text().isBlank()).count();
            boolean uncertain = pages.stream().anyMatch(page -> page.text().contains("[unreadable]")
                    || (page.ocrConfidence() != null && page.ocrConfidence() < 85));
            active.setExtractionState(readable == 0 ? "UNREADABLE" : readable == pages.size() && !uncertain ? "READY" : "PARTIAL");
            active.setPageManifest(pages.stream().map(page -> (page.pageNumber() == null ? "file" : page.pageNumber())
                    + ":" + page.method() + (page.ocrConfidence() == null ? "" : ":" + Math.round(page.ocrConfidence()))).collect(java.util.stream.Collectors.joining(",")));
            report.setScan(active);
            DiagnosticReport saved = reports.saveAndFlush(report);
            saved.setReportPdfUrl(pdf.generateAndUpload(saved, active));
            active.setReport(saved);
            active.setStatus(COMPLETED);
            active.setAnalysisToken(null);
            active.setFailureCode(null);
        });
    }

    private void remove(Long id) {
        try {
            transaction.executeWithoutResult(status -> {
                ScanUpload scan = scans.lockById(id).orElse(null);
                if (scan == null || scan.getStatus() != DELETE_PENDING) return;
                if (scan.getReport() != null) pdf.deleteReport(scan.getReport().getReportPdfUrl());
                storage.deleteScan(scan.getFileUrl());
                index.delete(id);
                scans.delete(scan);
            });
            log.info("Diagnostic deletion processed");
        } catch (RuntimeException ex) {
            // The row remains DELETE_PENDING and the idempotent object delete can be retried.
            log.error("Diagnostic deletion failed; will retry");
        }
    }
}

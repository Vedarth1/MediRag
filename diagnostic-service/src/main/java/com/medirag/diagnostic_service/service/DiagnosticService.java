package com.medirag.diagnostic_service.service;

import com.medirag.diagnostic_service.dto.*;
import com.medirag.diagnostic_service.entity.*;
import com.medirag.diagnostic_service.repository.*;
import com.medirag.diagnostic_service.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class DiagnosticService {

    private final ScanUploadRepository scanRepository;
    private final DiagnosticReportRepository reportRepository;
    private final MinioService minioService;
    private final ReportTextExtractionService reportTextExtractionService;
    private final JwtUtil jwtUtil;
    private final PdfReportService pdfReportService;
    private final WorkspaceAdmission admission;
    @org.springframework.beans.factory.annotation.Autowired
    private PrivateDocumentIndex privateIndex;
    @org.springframework.beans.factory.annotation.Autowired
    private WorkspaceQuota quota;
    private final DocumentConversationRepository conversations;
    private final org.springframework.transaction.support.TransactionTemplate transaction;

    @org.springframework.beans.factory.annotation.Value("${workspace.max-storage-bytes:209715200}")
    private long maxStorageBytes = 209715200L;

    static final int MAX_ATTEMPTS = 3;
    @org.springframework.beans.factory.annotation.Value("${workspace.max-pending:10}")
    private int maxPending = 10;

    private static final List<String> ALLOWED_TYPES = List.of(
        "image/jpeg", "image/png", "image/webp",
        "application/pdf",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "text/plain"
    );

    // ── Upload (entry point — same for both pipelines) ────────────────────

    public ScanUploadResponse uploadScan(MultipartFile file,
                                          String scanType,
                                          String authHeader) {
        Long patientId   = extractUserId(authHeader);
        String patientEmail = extractEmail(authHeader);
        String contentType  = file.getContentType();

        if (!ALLOWED_TYPES.contains(contentType)) {
            throw new RuntimeException("Invalid file type: " + contentType +
                    ". Allowed: JPEG, PNG, WebP, PDF, DOCX, TXT");
        }
        if (file.isEmpty() || file.getSize() > 20 * 1024 * 1024) {
            throw new RuntimeException("File too large. Maximum 20MB.");
        }

        validateFileSignature(file, contentType);
        if(contentType.startsWith("image/")) {
            try (var input = file.getInputStream()) { LocalOcrService.decode(input); }
            catch (java.io.IOException e) { throw new IllegalArgumentException("Invalid or oversized image"); }
        }
        if (file.getOriginalFilename() == null || file.getOriginalFilename().length() > 255
                || file.getOriginalFilename().contains("/") || file.getOriginalFilename().contains("\\")) {
            throw new IllegalArgumentException("Invalid filename");
        }

        boolean isReport = reportTextExtractionService.isReportFile(contentType);
        String pipeline  = isReport ? "REPORT" : "IMAGE";

        ScanUpload.ScanType requestedType = parseScanType(scanType);
        String digest = contentHash(file);
        return transaction.execute(tx -> persistUpload(file,patientId,patientEmail,contentType,isReport,pipeline,requestedType,digest));
    }

    private ScanUploadResponse persistUpload(MultipartFile file, Long patientId, String patientEmail, String contentType,
                                            boolean isReport, String pipeline, ScanUpload.ScanType requestedType, String digest) {
        admission.lock(patientId);
        var duplicate = scanRepository.findByPatientIdAndContentSha256AndScanType(patientId, digest, requestedType);
        if (duplicate.isPresent()) {
            ScanUpload existing = duplicate.get();
            if (existing.getStatus() == ScanUpload.ScanStatus.DELETE_PENDING) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Document deletion in progress");
            }
            ScanUploadResponse response = toScanResponse(existing);
            response.setDuplicate(true);
            return response;
        }
        enforceQueueLimit(patientId);
        Long used = scanRepository.totalStorage(patientId);
        if ((used == null ? 0 : used) > maxStorageBytes - file.getSize())
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Storage quota exceeded");
        if (quota != null) quota.upload(patientId, !isReport, contentType.equals("application/pdf") || !isReport);
        String objectName = minioService.uploadScan(file, patientId);

        ScanUpload scan = ScanUpload.builder()
                .patientId(patientId)
                .patientEmail(patientEmail)
                .fileName(file.getOriginalFilename())
                .fileUrl(objectName)
                .contentType(contentType)
                .fileSizeBytes(file.getSize())
                .scanType(requestedType)
                .contentSha256(digest)
                .analysisAttempts(0)
                .pipeline(pipeline)
                .status(ScanUpload.ScanStatus.UPLOADED)
                .build();

        org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            try { minioService.deleteScan(objectName); }
                            catch (RuntimeException ex) { log.error("Upload rollback storage cleanup failed"); }
                        }
                    }
                });
        ScanUpload saved = scanRepository.save(scan);
        log.info("Scan {} saved — pipeline={}", saved.getId(), pipeline);

        return toScanResponse(saved);
    }

    @Transactional
    public void requestScanDeletion(Long scanId, String authHeader) {
        Long patientId = extractUserId(authHeader);
        admission.lock(patientId);
        ScanUpload scan = scanRepository.lockOwned(scanId, patientId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND));
        if (scan.getStatus() == ScanUpload.ScanStatus.ANALYSING) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT, "Analysis in progress");
        }
        // A conversation can contain excerpts and questions about this document. Remove the dependent history.
        conversations.deleteAll(conversations.findByOwnerAndDocument(patientId, scanId));
        if (scan.getStatus() != ScanUpload.ScanStatus.DELETE_PENDING) {
            scan.setStatus(ScanUpload.ScanStatus.DELETE_PENDING);
            scan.setDeletionRetryAt(null);
            scan.setDeletionAttempts(0);
        }
    }

    @Transactional(readOnly = true)
    public ScanUploadResponse getStatus(Long scanId, String authHeader) {
        return toScanResponse(scanRepository.findOwnedSummary(scanId, extractUserId(authHeader))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }

    @Transactional(readOnly = true)
    public List<PrivateDocumentIndex.ValueEvidence> values(Long scanId, String authHeader) {
        ScanUpload scan = scanRepository.findByIdAndPatientId(scanId, extractUserId(authHeader))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (scan.getStatus() != ScanUpload.ScanStatus.COMPLETED) throw new ResponseStatusException(HttpStatus.CONFLICT);
        return privateIndex.values(scan);
    }

    @Transactional(readOnly = true)
    public WorkspaceQuota.Usage usage(String authHeader) {
        long owner = extractUserId(authHeader);
        Long used = scanRepository.totalStorage(owner);
        return quota.usage(owner, used == null ? 0 : used, maxStorageBytes);
    }

    @Transactional(readOnly = true)
    public Page<ScanUploadResponse> listDocuments(String status, int page, int size, String authHeader) {
        if (page < 0 || size < 1 || size > 50 || page > 10000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Long owner = extractUserId(authHeader);
        var pageable = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "uploadedAt", "id"));
        if (status == null || status.isBlank()) return scanRepository.findOwnedSummaries(owner,pageable).map(this::toScanResponse);
        try {
            return scanRepository.findOwnedSummariesByStatus(owner, ScanUpload.ScanStatus.valueOf(status.toUpperCase(java.util.Locale.ROOT)),pageable)
                    .map(this::toScanResponse);
        } catch (IllegalArgumentException ex) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST); }
    }

    @Transactional
    public ScanUploadResponse retry(Long scanId, String authHeader) {
        Long owner = extractUserId(authHeader);
        admission.lock(owner);
        ScanUpload scan = scanRepository.lockOwned(scanId, owner)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        if (!retryable(scan) || reportRepository.findByScanId(scanId).isPresent()) throw new ResponseStatusException(HttpStatus.CONFLICT);
        enforceQueueLimit(owner);
        if (quota != null) quota.retry(owner, scan.getContentType().equals("application/pdf") || "IMAGE".equals(scan.getPipeline()));
        scan.setStatus(ScanUpload.ScanStatus.UPLOADED);
        scan.setAnalysisToken(null);
        scan.setAnalysisStartedAt(null);
        scan.setFailureCode(null);
        return toScanResponse(scan);
    }

    private void enforceQueueLimit(Long owner) {
        if (scanRepository.countByPatientIdAndStatusIn(owner, List.of(ScanUpload.ScanStatus.UPLOADED, ScanUpload.ScanStatus.ANALYSING)) >= maxPending) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Document queue is full");
        }
    }

    static boolean retryable(ScanMetadata scan) {
        return scan.getStatus() == ScanUpload.ScanStatus.FAILED && scan.attempts() < MAX_ATTEMPTS
                && !"INVALID_DOCUMENT".equals(scan.getFailureCode());
    }

    static String contentHash(MultipartFile file) {
        try (var stream = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int length;
            while ((length = stream.read(buffer)) != -1) digest.update(buffer, 0, length);
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception ex) { throw new IllegalArgumentException("Unable to fingerprint document"); }
    }

    // ── Existing read endpoints — unchanged ───────────────────────────────

    public List<ScanUploadResponse> getMyScan(String authHeader,int page,int size) {
        if (page < 0 || page > 10000 || size < 1 || size > 100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Long patientId = extractUserId(authHeader);
        return scanRepository.findOwnedSummaryList(patientId,PageRequest.of(page,size))
                .stream().map(this::toScanResponse).collect(Collectors.toList());
    }

    @Transactional(readOnly = true)
    public DiagnosticReportResponse getReport(Long scanId, String authHeader) {
        Long patientId = extractUserId(authHeader);

        ScanUpload scan = scanRepository.findByIdAndPatientId(scanId, patientId)
                .orElseThrow(() -> new RuntimeException("Scan not found"));

        if (scan.getStatus() != ScanUpload.ScanStatus.COMPLETED) {
            throw new RuntimeException("Report not ready. Status: " + scan.getStatus());
        }

        DiagnosticReport report = reportRepository.findByScanId(scanId)
                .orElseThrow(() -> new RuntimeException("Report not found"));

        return toReportResponse(report, scan);
    }

    public PresignedUrlResponse getPresignedUrl(Long scanId, String authHeader) {
        Long patientId = extractUserId(authHeader);

        ScanUpload scan = scanRepository.findByIdAndPatientId(scanId, patientId)
                .orElseThrow(() -> new RuntimeException("Scan not found"));

        if (scan.getStatus() == ScanUpload.ScanStatus.DELETE_PENDING) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        }
        return PresignedUrlResponse.builder()
                .url(minioService.generatePresignedUrl(scan.getFileUrl()))
                .expiryMinutes(15)
                .fileName(scan.getFileName())
                .build();
    }

    static void validateFileSignature(MultipartFile file, String contentType) {
        try (var stream = file.getInputStream()) {
            byte[] bytes = stream.readNBytes(12);
            String prefix = new String(bytes, java.nio.charset.StandardCharsets.ISO_8859_1);
            boolean valid = switch (contentType) {
                case "image/jpeg" -> prefix.startsWith("\u00ff\u00d8\u00ff");
                case "image/png" -> prefix.startsWith("\u0089PNG\r\n\u001a\n");
                case "image/webp" -> prefix.startsWith("RIFF") && prefix.length() == 12 && prefix.endsWith("WEBP");
                case "application/pdf" -> prefix.startsWith("%PDF-");
                case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> prefix.startsWith("PK\u0003\u0004");
                case "text/plain" -> !prefix.contains("\u0000");
                default -> false;
            };
            if (!valid) throw new IllegalArgumentException("Unexpected file signature");
        } catch (java.io.IOException ex) {
            throw new IllegalArgumentException("Unable to read upload", ex);
        }
    }

    // ── Helpers ───────────────────────────────────────────────────────────

    private Long extractUserId(String h) {
        return jwtUtil.extractUserId(h.replace("Bearer ", ""));
    }

    private String extractEmail(String h) {
        return jwtUtil.extractEmail(h.replace("Bearer ", ""));
    }

    private ScanUpload.ScanType parseScanType(String type) {
        try   { return ScanUpload.ScanType.valueOf(type.toUpperCase()); }
        catch (Exception e) { return ScanUpload.ScanType.XRAY; }
    }

    private ScanUploadResponse toScanResponse(ScanMetadata s) {
        return ScanUploadResponse.builder()
                .id(s.getId())
                .fileName(s.getFileName())
                .scanType(s.getScanType().name())
                .status(s.getStatus().name())
                .uploadedAt(s.getUploadedAt())
                .reportReady(s.getStatus() == ScanUpload.ScanStatus.COMPLETED)
                .contentType(s.getContentType())
                .fileSizeBytes(s.getFileSizeBytes())
                .pipeline(s.getPipeline())
                .analysisStartedAt(s.getAnalysisStartedAt())
                .analysisAttempts(s.attempts())
                .failureCode(s.getFailureCode())
                .indexedChunks(s.getIndexedChunks())
                .extractionState(s.getExtractionState())
                .pageManifest(s.getPageManifest())
                .retryable(retryable(s))
                .build();
    }

    private DiagnosticReportResponse toReportResponse(DiagnosticReport r, ScanUpload scan) {
        List<FindingResponse> findings = r.getFindings().stream()
                .map(f -> FindingResponse.builder()
                        .id(f.getId())
                        .condition(f.getCondition())
                        .confidence(f.getConfidence())
                        .severity(f.getSeverity() != null ? f.getSeverity().name() : null)
                        .location(f.getLocation())
                        .boundingBox(f.getBoundingBox())
                        .sourceChunkId(f.getSourceChunkId())
                        .sourceTitle(f.getSourceTitle())
                        .sourceUrl(f.getSourceUrl())
                        .evidenceExcerpt(f.getEvidenceExcerpt())
                        .build())
                .collect(Collectors.toList());

        return DiagnosticReportResponse.builder()
                .id(r.getId())
                .scanId(scan.getId())
                .fileName(scan.getFileName())
                .summary(r.getSummary())
                .overallConfidence(r.getOverallConfidence())
                .findings(findings)
                .reportPdfUrl(pdfReportService.accessUrl(r.getReportPdfUrl()))
                .generatedAt(r.getGeneratedAt())
                .build();
    }
}
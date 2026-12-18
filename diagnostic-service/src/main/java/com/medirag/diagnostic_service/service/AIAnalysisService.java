package com.medirag.diagnostic_service.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.diagnostic_service.dto.RetrievedChunkDto;
import com.medirag.diagnostic_service.entity.DiagnosticReport;
import com.medirag.diagnostic_service.entity.Finding;
import com.medirag.diagnostic_service.entity.ScanUpload;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Slf4j
public class AIAnalysisService {

    @Value("${openai.api-key}")
    private String apiKey;

    @Value("${openai.api-url}")
    private String apiUrl;

    @Value("${openai.model}")
    private String model;

    @Value("${rag.preliminary-vision-max-tokens:150}")
    private int stage1MaxTokens;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final MinioService minioService;
    private final RetrievalService retrievalService;
    private final PromptBuilderService promptBuilder;

    // ══ IMAGE PIPELINE ════════════════════════════════════════════════════

    /**
     * Two-stage RAG pipeline for X-ray and medical images.
     *
     * Stage 1: Lightweight Vision call → extract radiological terms as text
     * Stage 2: Full Vision call with image + retrieved medical context
     */
    public DiagnosticReport analyseXray(ScanUpload scan) {
        if (apiKey == null || apiKey.isBlank()) return buildFallbackReport(scan);
        try {
            String base64Image = minioService.getBase64Encoded(scan.getFileUrl());
            String mimeType    = scan.getContentType() != null
                    ? scan.getContentType() : "image/jpeg";
            String imageDataUrl = "data:" + mimeType + ";base64," + base64Image;

            // ── Stage 1 — Extract radiological terms ────────────────────
            log.info("Stage 1: extracting radiological terms from scan {}", scan.getId());
            String radiologicalTerms = extractRadiologicalTerms(imageDataUrl);


            // ── Retrieval — Find relevant knowledge chunks ───────────────
            List<RetrievedChunkDto> sources = retrievalService.retrieveForImageStructured(radiologicalTerms);
            if (sources.isEmpty()) return buildFallbackReport(scan);
            String retrievedContext = retrievalService.formatChunksAsContext(sources);
            log.info("Retrieved context length: {} chars for scan {}",
                    retrievedContext.length(), scan.getId());

            // ── Stage 2 — Full analysis with retrieved context ───────────
            log.info("Stage 2: full analysis for scan {}", scan.getId());
            String analysisJson = performImageAnalysis(imageDataUrl, retrievedContext);
            return parseAnalysisResponse(analysisJson, scan, sources);

        } catch (Exception e) {
            log.error("Image analysis failed for scan");
            throw new IllegalStateException("Diagnostic provider unavailable");
        }
    }

    /**
     * Stage 1 — minimal Vision call to extract radiological terms.
     * Uses low max_tokens to keep this call fast and cheap.
     */
    private String extractRadiologicalTerms(String imageDataUrl) {
        try {
            Map<String, Object> requestBody = Map.of(
                "model", model,
                "messages", List.of(
                    Map.of("role", "system", "content",
                        promptBuilder.buildStage1SystemPrompt()),
                    Map.of("role", "user", "content", List.of(
                        Map.of("type", "text",
                               "text", promptBuilder.buildStage1UserPrompt()),
                        Map.of("type", "image_url",
                               "image_url", Map.of("url", imageDataUrl, "detail", "low"))
                    ))
                ),
                "max_tokens", stage1MaxTokens
            );

            ResponseEntity<Map> response = restTemplate.postForEntity(
                    apiUrl, new HttpEntity<>(requestBody, buildHeaders()), Map.class);

            String terms = extractContent(response);
            return terms != null ? terms.trim() : "";

        } catch (Exception e) {
            // Stage 1 failing is not fatal — retrieval will return empty context
            // and Stage 2 will still produce a report from model knowledge alone
            log.warn("Stage 1 term extraction failed");
            throw new IllegalStateException("Diagnostic provider unavailable");
        }
    }

    /**
     * Stage 2 — full structured analysis with retrieved context injected.
     */
    private String performImageAnalysis(String imageDataUrl, String retrievedContext) {
        Map<String, Object> requestBody = Map.of(
            "model", model,
            "messages", List.of(
                Map.of("role", "system", "content",
                    promptBuilder.buildStage2SystemPrompt()),
                Map.of("role", "user", "content", List.of(
                    Map.of("type", "text",
                           "text", promptBuilder.buildStage2UserPrompt(retrievedContext)),
                    Map.of("type", "image_url",
                           "image_url", Map.of("url", imageDataUrl, "detail", "high"))
                ))
            ),
            "max_tokens", 1500
        );

        ResponseEntity<Map> response = restTemplate.postForEntity(
                apiUrl, new HttpEntity<>(requestBody, buildHeaders()), Map.class);

        return extractContent(response);
    }

    // ══ REPORT PIPELINE ═══════════════════════════════════════════════════

    /**
     * Single-stage RAG pipeline for text-based medical reports (PDF/DOCX/TXT).
     *
     * reportChunks  — text chunks from ReportTextExtractionService
     * fullReportText — the complete extracted text (for the prompt context)
     */
    public DiagnosticReport analyseReport(ScanUpload scan,
                                           List<String> reportChunks,
                                           String fullReportText) {
        if (apiKey == null || apiKey.isBlank()) return buildFallbackReport(scan);
        try {
            log.info("Report pipeline: retrieving context for {} chunks, scan {}",
                    reportChunks.size(), scan.getId());

            // ── Retrieval — embed report chunks, find relevant knowledge ─
            List<RetrievedChunkDto> sources = retrievalService.retrieveForReportStructured(reportChunks);
            if (sources.isEmpty()) return buildFallbackReport(scan);
            String retrievedContext = retrievalService.formatChunksAsContext(sources);
            log.info("Retrieved context length: {} chars for report scan {}",
                    retrievedContext.length(), scan.getId());

            // ── Single LLM call — report text + retrieved context ────────
            log.info("Report analysis: calling LLM for scan {}", scan.getId());
            String analysisJson = performReportAnalysis(fullReportText, retrievedContext);

            DiagnosticReport report = parseAnalysisResponse(analysisJson, scan, sources);

            // Original upload remains the source of truth; avoid duplicating sensitive text.
            return report;

        } catch (Exception e) {
            log.error("Report analysis failed for scan");
            throw new IllegalStateException("Diagnostic provider unavailable");
        }
    }

    /**
     * LLM call for the report pipeline — text only, no image.
     * Uses the same model endpoint as image pipeline (Groq/OpenAI
     * both support text-only requests with the same API shape).
     */
    private String performReportAnalysis(String fullReportText, String retrievedContext) {
        Map<String, Object> requestBody = Map.of(
            "model", model,
            "messages", List.of(
                Map.of("role", "system", "content",
                    promptBuilder.buildStage2SystemPrompt()),
                Map.of("role", "user", "content",
                    promptBuilder.buildReportUserPrompt(fullReportText, retrievedContext))
            ),
            "max_tokens", 1500
        );

        ResponseEntity<Map> response = restTemplate.postForEntity(
                apiUrl, new HttpEntity<>(requestBody, buildHeaders()), Map.class);

        return extractContent(response);
    }

    // ══ SHARED ════════════════════════════════════════════════════════════

    private HttpHeaders buildHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);
        return headers;
    }

    private String extractContent(ResponseEntity<Map> response) {
        List<Map<String, Object>> choices =
            (List<Map<String, Object>>) response.getBody().get("choices");
        Map<String, Object> message =
            (Map<String, Object>) choices.get(0).get("message");
        return (String) message.get("content");
    }

    DiagnosticReport parseAnalysisResponse(String rawContent, ScanUpload scan, List<RetrievedChunkDto> sources) {
        try {
            if (rawContent == null || rawContent.length() > 16000) return buildFallbackReport(scan);
            String clean = rawContent
                    .replaceAll("(?s)```json\\s*", "")
                    .replaceAll("(?s)```\\s*", "")
                    .trim();

            Map<String, Object> parsed = objectMapper.readValue(clean, Map.class);

            DiagnosticReport report = DiagnosticReport.builder()
                    .scan(scan)
                    .summary("AI-generated educational findings require clinician review. "
                            + "Seek urgent professional help for severe or worsening symptoms.")
                    .overallConfidence(toDouble(parsed.get("overallConfidence")))
                    .findings(new ArrayList<>())
                    .build();

            List<Map<String, Object>> findingsData =
                (List<Map<String, Object>>) parsed.get("findings");

            if (findingsData != null && findingsData.size() <= 20) {
                for (Map<String, Object> f : findingsData) {
                    if (!(f.get("sourceChunkId") instanceof Number id)
                            || !(f.get("evidenceExcerpt") instanceof String excerpt)
                            || excerpt.length() < 15 || excerpt.length() > 500) {
                        return buildFallbackReport(scan);
                    }
                    RetrievedChunkDto source = sources.stream()
                            .filter(chunk -> chunk.getChunkId().equals(id.longValue())
                                    && chunk.getContent().contains(excerpt))
                            .findFirst().orElse(null);
                    if (source == null) return buildFallbackReport(scan);
                    String condition = (String) f.get("condition");
                    if (condition == null || condition.isBlank() || condition.length() > 255) {
                        return buildFallbackReport(scan);
                    }
                    Finding finding = Finding.builder()
                            .sourceChunkId(source.getChunkId())
                            .sourceTitle(source.getSourceTitle())
                            .sourceUrl(source.getSourceUrl())
                            .evidenceExcerpt(excerpt)
                            .report(report)
                            .condition((String) f.get("condition"))
                            .confidence(toDouble(f.get("confidence")))
                            .severity(parseSeverity((String) f.get("severity")))
                            .location((String) f.get("location"))
                            .boundingBox(objectMapper.writeValueAsString(
                                    f.get("boundingBox")))
                            .build();
                    report.getFindings().add(finding);
                }
            }

            return report.getFindings().isEmpty() ? buildFallbackReport(scan) : report;

        } catch (Exception e) {
            log.error("Failed to parse AI response for scan");
            return buildFallbackReport(scan);
        }
    }

    private DiagnosticReport buildFallbackReport(ScanUpload scan) {
        DiagnosticReport report = DiagnosticReport.builder()
                .scan(scan)
                .summary("Insufficient verified evidence for automated analysis. " +
                         "Please consult a radiologist.")
                .overallConfidence(0.0)
                .findings(new ArrayList<>())
                .build();

        return report;
    }

    private Finding.Severity parseSeverity(String s) {
        return Finding.Severity.valueOf(s.toUpperCase(java.util.Locale.ROOT));
    }

    private Double toDouble(Object val) {
        if (!(val instanceof Number number)) throw new IllegalArgumentException("Invalid confidence");
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("Invalid confidence");
        return value;
    }
}
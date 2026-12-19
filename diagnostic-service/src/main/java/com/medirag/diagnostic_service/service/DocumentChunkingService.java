package com.medirag.diagnostic_service.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits long text into overlapping chunks suitable for embedding.
 *
 * Used by two separate pipelines:
 * 1. KnowledgeIngestionService — chunks medical reference documents
 *    before embedding and storing in pgvector knowledge base
 * 2. ReportTextExtractionService — chunks extracted report text
 *    before embedding for per-chunk retrieval at analysis time
 *
 * Chunking strategy: sentence-aware splitting.
 * We do NOT cut blindly at character count — we find the nearest
 * sentence boundary so each chunk is a complete thought.
 * Overlap ensures context is not lost at chunk boundaries.
 */
@Service
@Slf4j
public class DocumentChunkingService {

    @Value("${rag.chunk-size:500}")
    private int chunkSize;

    @Value("${rag.chunk-overlap:50}")
    private int chunkOverlap;


    /**
     * Splits text into overlapping chunks using sentence-aware boundaries.
     *
     * @param text  The full text to chunk (extracted from PDF/DOCX/TXT
     *              or raw medical reference content)
     * @return      Ordered list of text chunks ready to embed
     */
    public List<String> chunk(String text) {
        if (text == null || text.isBlank()) {
            log.warn("chunk() called with null/blank text — returning empty list");
            return List.of();
        }

        if (chunkSize <= 0 || chunkOverlap < 0 || chunkOverlap >= chunkSize) {
            throw new IllegalStateException("Invalid RAG chunk configuration");
        }
        String normalised = normalise(text);

        // If text is short enough to be a single chunk, return it directly
        // — no splitting needed, avoids unnecessary fragmentation of
        // already-concise content like a lab result or short clinical note
        if (normalised.length() <= chunkSize) {
            log.debug("Text fits in single chunk ({} chars)", normalised.length());
            return List.of(normalised);
        }

        List<String> chunks = buildChunks(normalised);

        log.info("Chunked {} chars into {} chunks (chunkSize={}, overlap={})",
                normalised.length(), chunks.size(), chunkSize, chunkOverlap);

        return chunks;
    }

    /**
     * Chunks text and returns each chunk tagged with its index.
     * Used by KnowledgeIngestionService so it can set KnowledgeChunk.chunkIndex
     * for ordering/debugging — which chunk in the source document this came from.
     */
    public List<IndexedChunk> chunkIndexed(String text) {
        List<String> chunks = chunk(text);
        List<IndexedChunk> indexed = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            indexed.add(new IndexedChunk(i, chunks.get(i)));
        }
        return indexed;
    }

    /** Keep report rows and heading boundaries intact wherever they fit. */
    public List<String> chunkPreservingRows(String text) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String raw : text.split("\\R")) {
            String row = raw.strip();
            if (row.isEmpty()) continue;
            if (current.length() + row.length() + 1 > chunkSize && !current.isEmpty()) {
                result.add(current.toString()); current.setLength(0);
            }
            if (row.length() > chunkSize) {
                result.addAll(chunk(row)); continue;
            }
            if (!current.isEmpty()) current.append("\n");
            current.append(row);
        }
        if (!current.isEmpty()) result.add(current.toString());
        return result;
    }

    // ── Internal splitting logic ─────────────────────────────────────────

    private String normalise(String text) {
        return text
                // Collapse multiple whitespace/newlines into single space
                .replaceAll("\\s+", " ")
                // Remove common PDF extraction artefacts
                .replaceAll("\\f", " ")        // form feed character
                .replaceAll("\\r", "")         // carriage return
                .trim();
    }

    private List<String> buildChunks(String text) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + chunkSize, text.length());
            if (end < text.length()) {
                int boundary = text.lastIndexOf(' ', end);
                if (boundary > start + Math.max(chunkOverlap, chunkSize / 2)) {
                    end = boundary;
                }
            }
            chunks.add(text.substring(start, end).trim());
            if (end == text.length()) break;
            start = Math.max(start + 1, end - chunkOverlap);
        }
        return chunks;
    }

    public record IndexedChunk(int index, String text) {}
}

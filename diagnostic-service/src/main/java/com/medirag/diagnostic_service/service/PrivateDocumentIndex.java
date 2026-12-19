package com.medirag.diagnostic_service.service;

import com.medirag.diagnostic_service.entity.*;
import com.medirag.diagnostic_service.repository.PrivateDocumentChunkRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

@Service
@RequiredArgsConstructor
public class PrivateDocumentIndex {
    private final PrivateDocumentChunkRepository repository;
    private final EmbeddingClient embedding;
    private final DocumentChunkingService chunking;
    private final com.fasterxml.jackson.databind.ObjectMapper mapper;

    public List<PrivateDocumentChunk> prepare(ScanUpload scan, List<ReportTextExtractionService.ReportPage> pages) {
        List<PrivateDocumentChunk> chunks = new ArrayList<>();
        for (var page : pages) {
            if (page.text().isBlank()) continue;
            for (String text : chunking.chunkPreservingRows(page.text())) {
                chunks.add(PrivateDocumentChunk.builder().scan(scan).pageNumber(page.pageNumber())
                        .method(page.method()).ocrConfidence(page.ocrConfidence()).content(text).structuredValues(values(text, page.text())).build());
            }
        }
        if (chunks.size() > 80) throw new ReportTextExtractionService.ReportExtractionException("Too many document chunks");
        if (chunks.isEmpty()) return chunks;
        var vectors = embedding.embedBatch(chunks.stream().map(PrivateDocumentChunk::getContent).toList());
        if (vectors == null || vectors.size() != chunks.size()) throw new IllegalStateException("Embedding unavailable");
        for (int i=0; i<chunks.size(); i++) chunks.get(i).setEmbedding(vectors.get(i));
        return chunks;
    }

    private String values(String chunk, String page) {
        try {
            return mapper.writeValueAsString(MedicalValueExtractor.extract(page).stream()
                    .filter(value -> chunk.contains(value.originalRow())).toList());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalStateException("Unable to store structured values");
        }
    }

    public record ValueEvidence(Integer page, String method, Double ocrConfidence, MedicalValueExtractor.Value value) {}
    public List<ValueEvidence> values(ScanUpload scan) {
        List<ValueEvidence> results = new ArrayList<>();
        for (var chunk : load(scan)) {
            if (chunk.getStructuredValues() == null) continue;
            try {
                List<MedicalValueExtractor.Value> values = mapper.readValue(chunk.getStructuredValues(),
                        new com.fasterxml.jackson.core.type.TypeReference<>() {});
                for (var value : values) results.add(new ValueEvidence(chunk.getPageNumber(),chunk.getMethod(),chunk.getOcrConfidence(),value));
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                throw new IllegalStateException("Invalid structured value index");
            }
        }
        return results.stream().distinct().toList();
    }

    /** Called only in the fenced completion transaction. */
    public void store(ScanUpload active, List<PrivateDocumentChunk> chunks) {
        repository.deleteForScan(active.getId());
        chunks.forEach(chunk -> chunk.setScan(active));
        repository.saveAll(chunks);
        active.setIndexVersion(1);
        active.setIndexedChunks(chunks.size());
    }

    public List<PrivateDocumentChunk> load(ScanUpload scan) {
        return repository.findOwned(scan.getId(), scan.getPatientId());
    }

    public void delete(Long scanId) { repository.deleteForScan(scanId); }
}

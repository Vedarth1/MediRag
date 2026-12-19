package com.medirag.diagnostic_service.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

public final class DocumentConversationDto {
    private DocumentConversationDto() {}

    public record Create(@NotBlank @Size(max = 120) String title,
                         @NotEmpty @Size(max = 3) List<@NotNull @Positive Long> scanIds) {}
    public record Rename(@NotBlank @Size(max = 120) String title) {}
    public enum Mode { AUTO, TEXT, VISUAL }
    public record Ask(@NotBlank @Size(max = 1000) String question, Mode mode) {
        public Ask(String question) { this(question, Mode.AUTO); }
    }
    public record Conversation(Long id, String title, List<Long> scanIds, LocalDateTime createdAt,
                               LocalDateTime updatedAt) {}
    public record Citation(Long scanId, String fileName, Integer pageNumber, String excerpt, String sourcePath,
                           String kind, Double ocrConfidence, String model) {
        public Citation(Long scanId, String fileName, Integer pageNumber, String excerpt, String sourcePath) {
            this(scanId, fileName, pageNumber, excerpt, sourcePath, "NATIVE_TEXT", null, null);
        }
    }
    public record Turn(Long id, String question, String answer, String outcome, List<Citation> citations,
                       LocalDateTime createdAt) {}
}

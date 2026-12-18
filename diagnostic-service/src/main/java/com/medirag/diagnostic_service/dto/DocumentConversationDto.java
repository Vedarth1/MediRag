package com.medirag.diagnostic_service.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;

public final class DocumentConversationDto {
    private DocumentConversationDto() {}

    public record Create(@NotBlank @Size(max = 120) String title,
                         @NotEmpty @Size(max = 3) List<@NotNull @Positive Long> scanIds) {}
    public record Rename(@NotBlank @Size(max = 120) String title) {}
    public record Ask(@NotBlank @Size(max = 1000) String question) {}
    public record Conversation(Long id, String title, List<Long> scanIds, LocalDateTime createdAt,
                               LocalDateTime updatedAt) {}
    public record Citation(Long scanId, String fileName, Integer pageNumber, String excerpt, String sourcePath) {}
    public record Turn(Long id, String question, String answer, String outcome, List<Citation> citations,
                       LocalDateTime createdAt) {}
}

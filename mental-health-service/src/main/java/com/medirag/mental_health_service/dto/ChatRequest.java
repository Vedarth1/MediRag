package com.medirag.mental_health_service.dto;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

@Data
public class ChatRequest {
    @NotBlank(message = "Message cannot be empty")
    @jakarta.validation.constraints.Size(max = 2000)
    private String message;
}

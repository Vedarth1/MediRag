package com.medirag.diagnostic_service.config;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import com.medirag.diagnostic_service.service.ReportTextExtractionService;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;

@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(
            MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new HashMap<>();
        ex.getBindingResult().getFieldErrors()
                .forEach(e -> fieldErrors.put(e.getField(), e.getDefaultMessage()));
        return ResponseEntity.badRequest().body(Map.of(
                "status", 400, "error", "Validation failed",
                "fields", fieldErrors, "timestamp", LocalDateTime.now().toString()));
    }

    @ExceptionHandler(org.springframework.security.access.AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied() {
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("status", 403, "error", "Access denied"));
    }

    @ExceptionHandler(org.springframework.web.server.ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleStatus(org.springframework.web.server.ResponseStatusException ex) {
        return ResponseEntity.status(ex.getStatusCode()).body(Map.of("status", ex.getStatusCode().value(), "error", "Request could not be completed"));
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<Map<String, Object>> handleRuntime(RuntimeException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of(
                "status", 400, "error", "Request could not be completed",
                "timestamp", LocalDateTime.now().toString()));
    }
    @ExceptionHandler(ReportTextExtractionService.ReportExtractionException.class)
        public ResponseEntity<Map<String, Object>> handleExtractionError(
                ReportTextExtractionService.ReportExtractionException ex) {
        return ResponseEntity.badRequest().body(Map.of(
                "status", 400,
                "error", "Request could not be completed",
                "hint", "Supported formats: PDF (text-based), DOCX, TXT",
                "timestamp", LocalDateTime.now().toString()
        ));
        }
}
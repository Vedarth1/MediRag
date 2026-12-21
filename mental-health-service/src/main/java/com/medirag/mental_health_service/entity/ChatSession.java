package com.medirag.mental_health_service.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "chat_sessions", schema = "mental_health", indexes = {
        @Index(name = "idx_chat_sessions_owner_recent", columnList = "user_id,last_message_at,id"),
        @Index(name = "idx_chat_sessions_owner_claim", columnList = "user_id,active_request_since")})
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ChatSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    // First message becomes the title — helps users find past sessions
    @Column(nullable = false)
    private String title;

    @Column(nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(nullable = false, updatable = false)
    private LocalDateTime createdAt;

    private LocalDateTime lastMessageAt;

    @Column(length = 36)
    private String activeRequestToken;
    private LocalDateTime activeRequestSince;

    // One session has many messages — load them when needed
    @OneToMany(mappedBy = "session", cascade = CascadeType.ALL,
               fetch = FetchType.LAZY, orphanRemoval = true)
    @OrderBy("sentAt ASC")   // always chronological order
    @Builder.Default
    private List<ChatMessage> messages = new ArrayList<>();

    @PrePersist
    protected void onCreate() {
        createdAt = LocalDateTime.now();
        lastMessageAt = LocalDateTime.now();
    }
}
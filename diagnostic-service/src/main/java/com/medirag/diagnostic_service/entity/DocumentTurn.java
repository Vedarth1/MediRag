package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "document_turns", schema = "diagnostic", indexes =
        @Index(name = "idx_document_turns_conversation_id", columnList = "conversation_id,id"))
@Getter @Setter @NoArgsConstructor
public class DocumentTurn {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "conversation_id", nullable = false)
    private DocumentConversation conversation;
    @Column(nullable = false, length = 1000)
    private String question;
    @Column(nullable = false, columnDefinition = "text")
    private String answer;
    @Column(nullable = false, length = 24)
    private String outcome;
    @Column(nullable = false, columnDefinition = "text")
    private String citationsJson;
    @Column(nullable = false)
    private LocalDateTime createdAt;
}

package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;

@Entity
@Table(name = "document_requests", schema = "diagnostic",
        uniqueConstraints = @UniqueConstraint(name = "uq_document_request_key", columnNames = {"conversation_id","request_key"}))
@Getter @Setter @NoArgsConstructor
public class DocumentRequest {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "conversation_id", nullable = false)
    @org.hibernate.annotations.OnDelete(action = org.hibernate.annotations.OnDeleteAction.CASCADE)
    private DocumentConversation conversation;

    @Column(nullable = false, length = 80)
    private String requestKey;
    @Column(nullable = false, length = 64)
    private String fingerprint;
    private Long turnId;
}

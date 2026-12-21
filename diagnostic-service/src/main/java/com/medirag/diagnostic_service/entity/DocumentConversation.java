package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "document_conversations", schema = "diagnostic", indexes =
        @Index(name = "idx_document_conversations_owner_updated", columnList = "owner_id,updated_at"))
@Getter @Setter @NoArgsConstructor
public class DocumentConversation {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Column(nullable = false)
    private Long ownerId;
    @Column(nullable = false, length = 120)
    private String title;

    @ElementCollection
    @CollectionTable(name = "document_conversation_scans", schema = "diagnostic",
            joinColumns = @JoinColumn(name = "conversation_id"),
            indexes = @Index(name = "idx_document_conversation_scan", columnList = "scan_id"))
    @Column(name = "scan_id", nullable = false)
    @OrderColumn(name = "position")
    @org.hibernate.annotations.BatchSize(size = 50)
    private List<Long> scanIds = new ArrayList<>();

    @OneToMany(mappedBy = "conversation", cascade = CascadeType.REMOVE, orphanRemoval = true)
    private List<DocumentTurn> turns = new ArrayList<>();

    @Column(nullable = false)
    private LocalDateTime createdAt;
    @Column(nullable = false)
    private LocalDateTime updatedAt;
    @Column(length = 36)
    private String activeToken;
    private LocalDateTime activeSince;
    private boolean cancelRequested;
}

package com.medirag.diagnostic_service.entity;

import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name="private_document_chunks", schema="diagnostic",
        indexes=@Index(name="idx_private_chunks_scan", columnList="scan_id"))
@Getter @Setter @Builder @NoArgsConstructor @AllArgsConstructor
public class PrivateDocumentChunk {
    @Id @GeneratedValue(strategy=GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch=FetchType.LAZY, optional=false)
    @JoinColumn(name="scan_id", nullable=false)
    private ScanUpload scan;
    private Integer pageNumber;
    @Column(nullable=false, length=20)
    private String method;
    private Double ocrConfidence;
    @Column(nullable=false, columnDefinition="text")
    private String content;
    @Column(columnDefinition="text")
    private String structuredValues;
    @JdbcTypeCode(SqlTypes.VECTOR)
    @Column(nullable=false, columnDefinition="vector(384)")
    private float[] embedding;
}

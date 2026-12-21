package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.PrivateDocumentChunk;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface PrivateDocumentChunkRepository extends JpaRepository<PrivateDocumentChunk, Long> {
    interface Evidence {
        Long getScanId();
        Integer getPageNumber();
        String getMethod();
        Double getOcrConfidence();
        String getContent();
        String getStructuredValues();
        float[] getEmbedding();
    }

    interface Values {
        Integer getPageNumber();
        String getMethod();
        Double getOcrConfidence();
        String getStructuredValues();
    }

    @Query("""
        select c.scan.id as scanId,c.pageNumber as pageNumber,c.method as method,c.ocrConfidence as ocrConfidence,
               c.content as content,c.structuredValues as structuredValues,c.embedding as embedding
        from PrivateDocumentChunk c where c.scan.id in :scans and c.scan.patientId = :owner
            and c.scan.status = :status order by c.id
        """)
    List<Evidence> findOwnedEvidence(@Param("scans") List<Long> scans,@Param("owner") Long owner,
            @Param("status") com.medirag.diagnostic_service.entity.ScanUpload.ScanStatus status);

    @Query("""
        select c.pageNumber as pageNumber,c.method as method,c.ocrConfidence as ocrConfidence,c.structuredValues as structuredValues
        from PrivateDocumentChunk c where c.scan.id = :scan and c.scan.patientId = :owner
            and c.scan.status = :status and c.structuredValues is not null order by c.id
        """)
    List<Values> findOwnedValues(@Param("scan") Long scan,@Param("owner") Long owner,
            @Param("status") com.medirag.diagnostic_service.entity.ScanUpload.ScanStatus status);

    @Modifying
    @Query("delete from PrivateDocumentChunk c where c.scan.id = :scan")
    void deleteForScan(@Param("scan") Long scan);
}

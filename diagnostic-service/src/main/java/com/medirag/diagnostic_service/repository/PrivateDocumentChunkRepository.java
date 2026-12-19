package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.PrivateDocumentChunk;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.List;

public interface PrivateDocumentChunkRepository extends JpaRepository<PrivateDocumentChunk, Long> {
    @Query("select c from PrivateDocumentChunk c where c.scan.id = :scan and c.scan.patientId = :owner order by c.id")
    List<PrivateDocumentChunk> findOwned(@Param("scan") Long scan, @Param("owner") Long owner);

    @Modifying
    @Query("delete from PrivateDocumentChunk c where c.scan.id = :scan")
    void deleteForScan(@Param("scan") Long scan);
}

package com.medirag.diagnostic_service.repository;

import com.medirag.diagnostic_service.entity.*;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(properties="spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
@EnabledIfEnvironmentVariable(named="MEDIRAG_DB_REVIEW_TEST",matches="true")
class PrivateIndexQueryIntegrationTest {
    @Autowired EntityManager em;
    @Autowired PrivateDocumentChunkRepository chunks;
    @Autowired ScanUploadRepository scans;

    private ScanUpload document(long owner,String name) {
        var scan=ScanUpload.builder().patientId(owner).patientEmail("fixture@example.test").fileName(name)
                .fileUrl("xrays/fixture/"+name).contentType("text/plain").status(ScanUpload.ScanStatus.COMPLETED)
                .pipeline("REPORT").build();
        em.persist(scan);
        float[] vector=new float[384];vector[0]=1;
        em.persist(PrivateDocumentChunk.builder().scan(scan).content("Synthetic text").method("TEXT").embedding(vector)
                .structuredValues("[]").build());
        return scan;
    }

    @Test void batchProjectionLoadsOnlySelectedCompletedOwnerDocuments() {
        var first=document(101L,"a.txt");var second=document(101L,"b.txt");var foreign=document(102L,"c.txt");
        em.flush();em.clear();
        var stats=em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();stats.clear();
        var evidence=chunks.findOwnedEvidence(List.of(first.getId(),second.getId(),foreign.getId()),101L,ScanUpload.ScanStatus.COMPLETED);
        assertEquals(2,evidence.size());
        assertEquals(384,evidence.getFirst().getEmbedding().length);
        assertEquals(1.0f,evidence.getFirst().getEmbedding()[0]);
        assertEquals(1,stats.getPrepareStatementCount());
        assertTrue(chunks.findOwnedValues(foreign.getId(),101L,ScanUpload.ScanStatus.COMPLETED).isEmpty());
    }
    @Test void metadataPageAvoidsReportLookups() {
        document(222L,"metadata-a.txt");document(222L,"metadata-b.txt");document(222L,"metadata-c.txt");
        em.flush();em.clear();
        var stats=em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();stats.clear();
        var page=scans.findOwnedSummaries(222L,org.springframework.data.domain.PageRequest.of(0,50,
                org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC,"uploadedAt","id")));
        assertEquals(3,page.getContent().size());
        assertEquals("metadata-c.txt",page.getContent().getFirst().getFileName());
        assertEquals(1,stats.getPrepareStatementCount());
    }
}

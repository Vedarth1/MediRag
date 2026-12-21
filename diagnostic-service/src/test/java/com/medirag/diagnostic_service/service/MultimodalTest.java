package com.medirag.diagnostic_service.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.diagnostic_service.dto.DocumentConversationDto.*;
import com.medirag.diagnostic_service.entity.ScanUpload;
import com.medirag.diagnostic_service.repository.PrivateDocumentChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MultimodalTest {
    @Test void ocrConfidenceIsExplicitAndUncertainNumbersAreMasked() {
        var result=LocalOcrService.parse("5\t1\t1\t1\t1\t1\t0\t0\t1\t1\t97.3\tGlucose\n"
                +"5\t1\t1\t1\t1\t2\t0\t0\t1\t1\t82\t123\n"
                +"5\t1\t1\t1\t2\t1\t0\t0\t1\t1\t96\tmg/dL");
        assertEquals("Glucose [unreadable]\nmg/dL",result.text());
        assertEquals(91.7666,result.confidence(),0.01);
    }

    @Test void structuredValuesPreservePrintedUnitsRangesFlagsAndDate() {
        var values=MedicalValueExtractor.extract("Report date: 2026-12-01\nGlucose | 108 | mg/dL | 70-99 | H\nSodium 140 mmol/L 135-145\nMissing [unreadable] mg/dL 70-99");
        assertEquals(2,values.size());
        assertEquals("108",values.getFirst().observedValue());
        assertEquals("mg/dL",values.getFirst().unit());
        assertEquals("70-99",values.getFirst().referenceRange());
        assertEquals("H",values.getFirst().laboratoryFlag());
        assertEquals("2026-12-01",values.getFirst().reportDate());
        assertNull(values.getLast().laboratoryFlag());
    }

    @Test void privateProviderPolicyRejectsUnapprovedExternalAndInsecureEndpoint() {
        assertFalse(PrivateProviderPolicy.permitted("https://api.example.test/chat",false));
        assertFalse(PrivateProviderPolicy.permitted("http://api.example.test/chat",true));
        assertTrue(PrivateProviderPolicy.permitted("https://api.example.test/chat",true));
        assertTrue(PrivateProviderPolicy.permitted("http://127.0.0.1:18089/chat",false));
        assertFalse(PrivateProviderPolicy.permitted("http://127.0.0.1.example.test/chat",false));
    }

    @Test void routeUsesVisionOnlyWhenRequestedOrNeeded() {
        assertFalse(DocumentAnswerService.requiresVision(Mode.AUTO,"Compare glucose values",true,false));
        assertTrue(DocumentAnswerService.requiresVision(Mode.AUTO,"Describe image label",true,false));
        assertTrue(DocumentAnswerService.requiresVision(Mode.AUTO,"What is displayed?",true,true));
        assertFalse(DocumentAnswerService.requiresVision(Mode.TEXT,"Describe image",true,true));
        assertTrue(DocumentAnswerService.requiresVision(Mode.VISUAL,"Describe label",true,false));
    }

    @Test void hybridSearchUsesExactTermsAndKeepsEvidenceAcrossSelectedDocuments() {
        var a=new DocumentAnswerService.Passage(1,1L,"a.pdf",1,"Glucose 108 mg/dL");
        var b=new DocumentAnswerService.Passage(2,2L,"b.pdf",1,"Glucose 115 mg/dL");
        var c=new DocumentAnswerService.Passage(3,1L,"a.pdf",2,"Other topic");
        var result=DocumentAnswerService.rankHybrid(List.of(a,b,c),List.of(new float[]{0,1},new float[]{0,1},new float[]{0,1}),
                List.of(new float[]{1,0}),.4,"Compare glucose");
        assertEquals(List.of(a,b),result);
    }

    @Test void cachedIndexDoesNotReadObjectOrEmbedAgainAndKeepsOcrProvenance() {
        var repo=mock(PrivateDocumentChunkRepository.class);
        var embedding=mock(EmbeddingClient.class);
        var storage=mock(MinioService.class);
        var scan=ScanUpload.builder().id(9L).patientId(5L).indexVersion(1).fileName("photo.png").pipeline("IMAGE").build();
        var chunk=mock(PrivateDocumentChunkRepository.Evidence.class);
        when(chunk.getScanId()).thenReturn(9L);
        when(chunk.getMethod()).thenReturn("OCR");
        when(chunk.getOcrConfidence()).thenReturn(93.0);
        when(chunk.getContent()).thenReturn("Synthetic glucose 108 mg/dL");
        when(chunk.getEmbedding()).thenReturn(new float[]{1,0});
        when(repo.findOwnedEvidence(List.of(9L),5L,ScanUpload.ScanStatus.COMPLETED)).thenReturn(List.of(chunk));
        when(embedding.embed("glucose")).thenReturn(new float[]{1,0});
        var service=new DocumentAnswerService(storage,mock(ReportTextExtractionService.class),mock(DocumentChunkingService.class),
                embedding,mock(RestTemplate.class),new ObjectMapper());
        ReflectionTestUtils.setField(service,"index",new PrivateDocumentIndex(repo,embedding,mock(DocumentChunkingService.class),new ObjectMapper()));
        var result=service.answer(List.of(scan),List.of(),"glucose",Mode.TEXT);
        assertEquals("EVIDENCE_ONLY",result.outcome());
        assertEquals("OCR",result.citations().getFirst().kind());
        assertEquals(93.0,result.citations().getFirst().ocrConfidence());
        verifyNoInteractions(storage); verify(embedding,never()).embedBatch(anyList());
        verify(repo).findOwnedEvidence(List.of(9L),5L,ScanUpload.ScanStatus.COMPLETED);
    }

    @Test void fabricatedNumericAnswerAndVisualSourceAreRejected() throws Exception {
        var service=new DocumentAnswerService(mock(MinioService.class),mock(ReportTextExtractionService.class),mock(DocumentChunkingService.class),
                mock(EmbeddingClient.class),mock(RestTemplate.class),new ObjectMapper());
        var passage=new DocumentAnswerService.Passage(1,1L,"synthetic.txt",null,"Glucose is 108 mg/dL.");
        assertEquals("RESPONSE_REJECTED",service.verify("{\"answer\":\"Glucose is 999 mg/dL.\",\"citations\":[{\"sourceId\":1,\"excerpt\":\"Glucose is 108 mg/dL.\"}]}",List.of(passage)).outcome());
        var image=ScanUpload.builder().id(3L).fileName("fixture.png").build();
        assertEquals("VISUAL_UNAVAILABLE",service.verifyVisual("{\"observations\":[{\"imageId\":2,\"observation\":\"Visible label\"}]}",List.of(image),List.of()).outcome());
        ReflectionTestUtils.setField(service,"visionModel","synthetic-vision");
        var valid=service.verifyVisual("{\"observations\":[{\"imageId\":1,\"observation\":\"Visible label\"}]}",List.of(image),List.of());
        assertEquals("VISUAL_OBSERVATION",valid.outcome());
        assertEquals("synthetic-vision",valid.citations().getFirst().model());
    }
    @Test void providerTokensAreOnlyReportedWhenReturnedByProvider() throws Exception {
        var mapper=new ObjectMapper();
        var result=new DocumentAnswerService.Result("fixture","ANSWERED",List.of());
        assertNull(DocumentAnswerService.withUsage(result,mapper.readTree("{}")).providerTokens());
        assertEquals(123,DocumentAnswerService.withUsage(result,mapper.readTree("{\"usage\":{\"total_tokens\":123}}")).providerTokens());
        assertNull(DocumentAnswerService.withUsage(result,mapper.readTree("{\"usage\":{\"total_tokens\":-1}}")).providerTokens());
    }
}

package com.medirag.diagnostic_service.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.diagnostic_service.dto.DocumentConversationDto;
import com.medirag.diagnostic_service.entity.*;
import com.medirag.diagnostic_service.repository.*;
import com.medirag.diagnostic_service.security.JwtUtil;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;

import static com.medirag.diagnostic_service.entity.ScanUpload.ScanStatus.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class DocumentWorkspaceTest {
    private final String TEXT = "Synthetic report contains marker ALPHA, observed in a fictional test specimen.";

    @Test void fingerprintDependsOnBytesAndRetryIsBounded() {
        var a = new MockMultipartFile("file", "a.txt", "text/plain", TEXT.getBytes());
        var b = new MockMultipartFile("file", "b.txt", "text/plain", TEXT.getBytes());
        var c = new MockMultipartFile("file", "a.txt", "text/plain", "different".getBytes());
        assertEquals(DiagnosticService.contentHash(a), DiagnosticService.contentHash(b));
        assertNotEquals(DiagnosticService.contentHash(a), DiagnosticService.contentHash(c));
        ScanUpload scan = ScanUpload.builder().status(FAILED).analysisAttempts(2).failureCode("LEASE_EXPIRED").build();
        assertTrue(DiagnosticService.retryable(scan));
        scan.setAnalysisAttempts(3);
        assertFalse(DiagnosticService.retryable(scan));
        scan.setAnalysisAttempts(0);
        scan.setFailureCode("INVALID_DOCUMENT");
        assertFalse(DiagnosticService.retryable(scan));
        scan.setFailureCode(null);
        scan.setStatus(ANALYSING);
        assertFalse(DiagnosticService.retryable(scan));
    }

    @Test void queueLimitRejectsNewUploadBeforeWritingToStorage() {
        ScanUploadRepository scans = mock(ScanUploadRepository.class);
        MinioService storage = mock(MinioService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.extractUserId("token")).thenReturn(7L);
        when(jwt.extractEmail("token")).thenReturn("synthetic@example.test");
        var file = new MockMultipartFile("file","report.txt","text/plain",TEXT.getBytes());
        when(scans.countByPatientIdAndStatusIn(eq(7L),anyList())).thenReturn(10L);
        var service = new DiagnosticService(scans,mock(DiagnosticReportRepository.class),storage,
                mock(ReportTextExtractionService.class),jwt,mock(PdfReportService.class),mock(WorkspaceAdmission.class),mock(DocumentConversationRepository.class),transactions());
        assertEquals(429,assertThrows(ResponseStatusException.class,()->service.uploadScan(file,"XRAY","Bearer token")).getStatusCode().value());
        verifyNoInteractions(storage);
    }

    @Test void retrievalRanksAndOnlyServerResolvedCitationsAreAccepted() {
        var a = new DocumentAnswerService.Passage(1, 42L, "synthetic.pdf", 2, TEXT);
        var b = new DocumentAnswerService.Passage(2, 43L, "other.txt", null, "Synthetic unrelated evidence.");
        var selected = DocumentAnswerService.rankHybrid(List.of(a,b), List.of(new float[]{1,0},new float[]{0,1}), List.of(new float[]{1,0}), .3,"ALPHA");
        assertEquals(List.of(a), selected);
        var service = new DocumentAnswerService(mock(MinioService.class), mock(ReportTextExtractionService.class),
                mock(DocumentChunkingService.class), mock(EmbeddingClient.class), mock(RestTemplate.class), new ObjectMapper());
        String valid = "{\"answer\":\"The report mentions marker ALPHA.\",\"citations\":[{\"sourceId\":1,\"excerpt\":\"Synthetic report contains marker ALPHA\"}]}";
        var result = service.verify(valid, selected);
        assertEquals("ANSWERED", result.outcome());
        assertEquals(42L, result.citations().getFirst().scanId());
        assertEquals(2, result.citations().getFirst().pageNumber());
        assertEquals("/api/diagnostics/42/view", result.citations().getFirst().sourcePath());
        assertEquals("RESPONSE_REJECTED", service.verify(valid.replace("sourceId\":1", "sourceId\":2"), selected).outcome());
        assertEquals("RESPONSE_REJECTED", service.verify(valid.replace("marker ALPHA\"", "fabricated quote\""), selected).outcome());
        assertEquals("NO_EVIDENCE", service.verify("{\"answer\":\"Unknown\",\"citations\":[]}", selected).outcome());
    }

    @Test void absentProviderReturnsOnlyRealRetrievedExcerptsAndUnrelatedQueryAbstains() {
        var storage = mock(MinioService.class);
        var extraction = mock(ReportTextExtractionService.class);
        var chunking = mock(DocumentChunkingService.class);
        var embedding = mock(EmbeddingClient.class);
        var provider = mock(RestTemplate.class);
        var document = ScanUpload.builder().id(4L).fileName("synthetic.txt").fileUrl("private-test-object").contentType("text/plain").build();
        when(storage.getFileStream("private-test-object")).thenAnswer(inv -> new ByteArrayInputStream(TEXT.getBytes()));
        when(extraction.extractPages(any(), eq("text/plain"))).thenReturn(List.of(new ReportTextExtractionService.ReportPage(null,TEXT)));
        when(chunking.chunk(TEXT)).thenReturn(List.of(TEXT));
        when(embedding.embedBatch(List.of(TEXT))).thenReturn(List.of(new float[]{1,0}));
        when(embedding.embed("matching")).thenReturn(new float[]{1,0});
        when(embedding.embed("unrelated")).thenReturn(new float[]{0,1});
        var service = new DocumentAnswerService(storage,extraction,chunking,embedding,provider,new ObjectMapper());
        org.springframework.test.util.ReflectionTestUtils.setField(service,"threshold",0.3);
        var match=service.answer(List.of(document),List.of(),"matching");
        assertEquals("EVIDENCE_ONLY",match.outcome()); assertEquals(TEXT,match.citations().getFirst().excerpt());
        var miss=service.answer(List.of(document),List.of(),"unrelated");
        assertEquals("NO_EVIDENCE",miss.outcome()); assertTrue(miss.citations().isEmpty());
        verifyNoInteractions(provider);
    }

    @Test void pdfPageReferencesAndNumericReportValuesArePreserved() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (PDDocument pdf = new PDDocument()) {
            for (String text : List.of("Synthetic page one contains a fictional baseline record.",
                    "Synthetic page two contains marker ALPHA in the fictional record.")) {
                PDPage page = new PDPage(); pdf.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pdf,page)) {
                    content.beginText(); content.setFont(PDType1Font.HELVETICA, 12); content.newLineAtOffset(20,700);
                    content.showText(text); content.endText();
                }
            }
            pdf.save(bytes);
        }
        var extraction = new ReportTextExtractionService(new DocumentChunkingService());
        var pages = extraction.extractPages(new ByteArrayInputStream(bytes.toByteArray()), "application/pdf");
        assertEquals(2,pages.size()); assertEquals(2,pages.get(1).pageNumber()); assertTrue(pages.get(1).text().contains("ALPHA"));
        var text = extraction.extractPages(new ByteArrayInputStream((TEXT + "\n123\n").getBytes()), "text/plain");
        assertNull(text.getFirst().pageNumber()); assertTrue(text.getFirst().text().contains("123"));
    }

    @Test void docxTableTextIsIncluded() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText(TEXT);
            doc.createTable(1,2).getRow(0).getCell(0).setText("Synthetic marker table");
            doc.getTables().getFirst().getRow(0).getCell(1).setText("456");
            doc.write(bytes);
        }
        var extraction = new ReportTextExtractionService(new DocumentChunkingService());
        var pages = extraction.extractPages(new ByteArrayInputStream(bytes.toByteArray()), "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        assertTrue(pages.getFirst().text().contains("456"));
        assertNull(pages.getFirst().pageNumber());
    }

    @Test void staleWorkerCannotPersistItsOlderAnalysis() {
        ScanUploadRepository scans = mock(ScanUploadRepository.class);
        DiagnosticReportRepository reports = mock(DiagnosticReportRepository.class);
        PrivateDocumentIndex index = mock(PrivateDocumentIndex.class);
        ScanUpload original = ScanUpload.builder().id(8L).pipeline("IMAGE").build();
        ScanUpload newer = ScanUpload.builder().id(8L).status(ANALYSING).analysisToken("newer").build();
        when(scans.lockById(8L)).thenReturn(Optional.of(newer));
        MinioService storage = mock(MinioService.class);
        when(storage.getFileStream(any())).thenReturn(new ByteArrayInputStream(new byte[1]));
        var extraction = mock(ReportTextExtractionService.class);
        when(extraction.extractImage(any())).thenReturn(List.of());
        var worker = new DiagnosticAnalysisWorker(scans,reports,storage,extraction,mock(PdfReportService.class),transactions(),index,mock(WorkspaceAdmission.class));
        worker.process(original,"older");
        verifyNoInteractions(reports);
        assertEquals("newer", newer.getAnalysisToken());
    }

    @Test void providerFailureMarksOnlyTheClaimedAttemptFailed() {
        ScanUploadRepository scans = mock(ScanUploadRepository.class);
        PrivateDocumentIndex index = mock(PrivateDocumentIndex.class);
        ScanUpload scan = ScanUpload.builder().id(8L).pipeline("IMAGE").build();
        MinioService storage = mock(MinioService.class);
        when(storage.getFileStream(any())).thenThrow(new IllegalStateException("fixture outage"));
        var worker = new DiagnosticAnalysisWorker(scans,mock(DiagnosticReportRepository.class),storage,
                mock(ReportTextExtractionService.class),mock(PdfReportService.class),transactions(),index,mock(WorkspaceAdmission.class));
        worker.process(scan,"claim");
        verify(scans).failClaim(8L, ANALYSING, FAILED, "claim", "PROCESSING_FAILED");
    }

    @Test void unavailableOrUnownedDocumentCannotCreateConversation() {
        ScanUploadRepository scans = mock(ScanUploadRepository.class);
        DocumentConversationRepository conversations = mock(DocumentConversationRepository.class);
        DocumentAnswerService answers = mock(DocumentAnswerService.class);
        JwtUtil jwt = mock(JwtUtil.class);
        when(jwt.extractUserId("token")).thenReturn(7L);
        var service = new DocumentConversationService(conversations,mock(DocumentTurnRepository.class),scans,answers,jwt,
                mock(WorkspaceAdmission.class),transactions(),new ObjectMapper(),mock(DocumentRequestRepository.class));
        when(scans.findByPatientIdAndIdIn(7L,List.of(1L,2L))).thenReturn(List.of(ScanUpload.builder().id(1L).build()));
        var err = assertThrows(ResponseStatusException.class, () -> service.create(new DocumentConversationDto.Create("test",List.of(1L,2L)), "Bearer token"));
        assertEquals(404,err.getStatusCode().value());
        verify(conversations,never()).save(any()); verifyNoInteractions(answers);
        when(scans.findByPatientIdAndIdIn(7L,List.of(1L))).thenReturn(List.of(ScanUpload.builder().id(1L).status(UPLOADED).pipeline("REPORT").build()));
        assertEquals(409, assertThrows(ResponseStatusException.class, () -> service.create(new DocumentConversationDto.Create("test",List.of(1L)), "Bearer token")).getStatusCode().value());
    }

    @Test void concurrentQuestionAndForeignConversationDoNotReachProvider() {
        var chats = mock(DocumentConversationRepository.class); var answers = mock(DocumentAnswerService.class);
        JwtUtil jwt = mock(JwtUtil.class); when(jwt.extractUserId("token")).thenReturn(7L);
        var service = new DocumentConversationService(chats,mock(DocumentTurnRepository.class),mock(ScanUploadRepository.class),answers,jwt,
                mock(WorkspaceAdmission.class),transactions(),new ObjectMapper(),mock(DocumentRequestRepository.class));
        assertEquals(404,assertThrows(ResponseStatusException.class,()->service.ask(2L,new DocumentConversationDto.Ask("test"),"Bearer token")).getStatusCode().value());
        var c = new DocumentConversation(); c.setActiveToken("active"); c.setActiveSince(LocalDateTime.now());
        when(chats.lockOwned(2L,7L)).thenReturn(Optional.of(c));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.ask(2L,new DocumentConversationDto.Ask("test"),"Bearer token")).getStatusCode().value());
        verifyNoInteractions(answers);
    }

    @Test void completedIdempotentRequestReturnsOriginalTurnWithoutProviderOrQuota() throws Exception {
        var chats=mock(DocumentConversationRepository.class);
        var turns=mock(DocumentTurnRepository.class);
        var requests=mock(DocumentRequestRepository.class);
        var provider=mock(DocumentAnswerService.class);
        var jwt=mock(JwtUtil.class);
        when(jwt.extractUserId("token")).thenReturn(7L);
        var conversation=new DocumentConversation();conversation.setId(2L);
        when(chats.lockOwned(2L,7L)).thenReturn(Optional.of(conversation));
        String fingerprint=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest("AUTO\nquestion".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var reservation=new DocumentRequest();reservation.setFingerprint(fingerprint);reservation.setTurnId(12L);
        when(requests.findByConversationIdAndRequestKey(2L,"fixture-key")).thenReturn(Optional.of(reservation));
        var turn=new DocumentTurn();turn.setId(12L);turn.setQuestion("question");turn.setAnswer("Prior answer");turn.setOutcome("ANSWERED");
        turn.setCitationsJson("[]");turn.setCreatedAt(LocalDateTime.now());
        when(turns.findByIdAndConversationId(12L,2L)).thenReturn(Optional.of(turn));
        var service=new DocumentConversationService(chats,turns,mock(ScanUploadRepository.class),provider,jwt,
                mock(WorkspaceAdmission.class),transactions(),new ObjectMapper(),requests);
        assertEquals(12L,service.ask(2L,new DocumentConversationDto.Ask("question"),"Bearer token","fixture-key").id());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.ask(2L,new DocumentConversationDto.Ask("different"),"Bearer token","fixture-key")).getStatusCode().value());
        reservation.setTurnId(null);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.ask(2L,new DocumentConversationDto.Ask("question"),"Bearer token","fixture-key")).getStatusCode().value());
        verifyNoInteractions(provider);
    }

    @Test void deletionBackoffIsBoundedAndIncreases() {
        long first=DiagnosticAnalysisWorker.deletionDelay(1);
        long later=DiagnosticAnalysisWorker.deletionDelay(8);
        assertTrue(first>=2 && first<=4);
        assertTrue(later>first && later<=375);
        assertTrue(DiagnosticAnalysisWorker.deletionDelay(30)<=375);
    }

    private TransactionTemplate transactions() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(call -> ((TransactionCallback<?>)call.getArgument(0)).doInTransaction(new SimpleTransactionStatus()));
        doAnswer(call -> { ((Consumer<TransactionStatus>)call.getArgument(0)).accept(new SimpleTransactionStatus()); return null; }).when(tx).executeWithoutResult(any());
        return tx;
    }
}

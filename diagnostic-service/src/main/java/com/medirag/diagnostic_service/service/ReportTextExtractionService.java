package com.medirag.diagnostic_service.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.ArrayList;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Extracts native text and local OCR evidence from uploaded medical reports and images.
 *
 * Supports:
 *   - PDF  (application/pdf)          — Apache PDFBox
 *   - DOCX (application/vnd.openxmlformats...) — Apache POI
 *   - TXT  (text/plain)               — direct stream read
 *
 * Scanned PDF pages and standalone medical photographs use the same bounded local OCR engine.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReportTextExtractionService {

    private final DocumentChunkingService chunkingService;
    @org.springframework.beans.factory.annotation.Autowired
    private LocalOcrService ocr;
    private static final int MAX_OCR_PAGES = 10;

    public static final Set<String> SUPPORTED_REPORT_TYPES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "text/plain"
    );

    private static final int MIN_EXTRACTABLE_LENGTH = 50;
    private static final int MAX_EXTRACTABLE_LENGTH = 24000;

    public boolean isReportFile(String contentType) {
        if (contentType == null) return false;
        return SUPPORTED_REPORT_TYPES.contains(contentType.toLowerCase().trim());
    }

    /**
     * Extracts raw text from a MultipartFile upload.
     */
    public String extractText(MultipartFile file) {
        try (InputStream stream = file.getInputStream()) {
            return extractText(stream, file.getContentType(), file.getOriginalFilename(), file.getSize());
        } catch (IOException e) {
            log.error("Multipart read failed");
            throw new ReportExtractionException("Failed to read uploaded file: " + e.getMessage());
        }
    }

    /**
     * Extracts raw text from an InputStream (e.g. from MinIO).
     * This avoids needing MockMultipartFile in production code.
     *
     * @param stream      The input stream to read from (caller is responsible for closing)
     * @param contentType MIME type of the file
     * @param fileName    Original filename (for error messages)
     * @param size        File size in bytes (for logging)
     */
    public String extractText(InputStream stream, String contentType,
                               String fileName, long size) {
        return extractPages(stream, contentType).stream().map(ReportPage::text).collect(Collectors.joining("\n"));
    }

    public record ReportPage(Integer pageNumber, String text, String method, Double ocrConfidence) {
        public ReportPage(Integer pageNumber, String text) { this(pageNumber, text, "NATIVE_TEXT", null); }
    }

    public List<ReportPage> extractImage(InputStream stream) {
        try {
            var image = LocalOcrService.decode(stream);
            return List.of(ocrPage(null, ocr.recognize(image)));
        } catch (IOException ex) {
            throw new ReportExtractionException("Invalid image");
        }
    }

    private ReportPage ocrPage(Integer page, LocalOcrService.Result result) {
        return new ReportPage(page, result.readable() ? clean(result.text()) : "",
                result.readable() ? "OCR" : "UNREADABLE", result.confidence());
    }

    /** Page numbers are only available for PDFs; DOCX/TXT have no fixed pagination. */
    public List<ReportPage> extractPages(InputStream stream, String contentType) {
        try {
            List<ReportPage> pages = switch (contentType) {
                case "application/pdf" -> extractPdfPages(stream);
                case "application/vnd.openxmlformats-officedocument.wordprocessingml.document" ->
                        List.of(new ReportPage(null, clean(extractFromDocx(stream))));
                case "text/plain" -> List.of(new ReportPage(null, clean(extractFromTxt(stream))));
                default -> throw new ReportExtractionException("Unsupported report format");
            };
            int length = pages.stream().mapToInt(page -> page.text().length()).sum();
            if (length > MAX_EXTRACTABLE_LENGTH) throw new ReportExtractionException("Report exceeds supported text length");
            if (!contentType.equals("application/pdf") && length < MIN_EXTRACTABLE_LENGTH) throw new ReportExtractionException("Report contains insufficient extractable text");
            return pages;
        } catch (ReportExtractionException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ReportExtractionException("Report could not be read", true);
        } catch (Exception ex) {
            log.error("Report text extraction failed");
            throw new ReportExtractionException("Unable to extract report text");
        }
    }

    /**
     * Convenience: extract + chunk from MultipartFile.
     */
    public List<String> extractAndChunk(MultipartFile file) {
        String text = extractText(file);
        List<String> chunks = chunkingService.chunk(text);
        log.info("Report split into {} chunks for embedding", chunks.size());
        return chunks;
    }

    /**
     * Convenience: extract + chunk from InputStream.
     */
    public List<String> extractAndChunk(InputStream stream, String contentType,
                                         String fileName, long size) {
        String text = extractText(stream, contentType, fileName, size);
        List<String> chunks = chunkingService.chunk(text);
        log.info("Report split into {} chunks for embedding", chunks.size());
        return chunks;
    }

    // ── Extractors ───────────────────────────────────────────────────────

    private List<ReportPage> extractPdfPages(InputStream stream) throws IOException {
        try (PDDocument doc = PDDocument.load(stream, org.apache.pdfbox.io.MemoryUsageSetting.setupMixed(8 * 1024 * 1024))) {
            if (doc.isEncrypted()) throw new ReportExtractionException("PDF is password-protected");
            if (doc.getNumberOfPages() > 50) throw new ReportExtractionException("PDF exceeds supported page count");
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            List<ReportPage> pages = new ArrayList<>();
            int length = 0;
            int ocrPages = 0;
            var renderer = new org.apache.pdfbox.rendering.PDFRenderer(doc);
            for (int page = 1; page <= doc.getNumberOfPages(); page++) {
                stripper.setStartPage(page);
                stripper.setEndPage(page);
                String text = stripper.getText(doc);
                length += text.length();
                if (length > MAX_EXTRACTABLE_LENGTH) throw new ReportExtractionException("Report exceeds supported text length");
                if (text.codePoints().filter(Character::isLetterOrDigit).count() >= 20) {
                    pages.add(new ReportPage(page, clean(text)));
                } else if (ocr != null && ocrPages++ < MAX_OCR_PAGES) {
                    var box = doc.getPage(page - 1).getCropBox();
                    float side = Math.max(box.getWidth(), box.getHeight());
                    if (!Float.isFinite(side) || side <= 0 || box.getWidth() <= 0 || box.getHeight() <= 0) {
                        pages.add(new ReportPage(page, "", "UNREADABLE", null));
                        continue;
                    }
                    float scale = Math.min(3f, 2400f / side);
                    var image = renderer.renderImage(page - 1, scale, org.apache.pdfbox.rendering.ImageType.GRAY);
                    pages.add(ocrPage(page, ocr.recognize(image)));
                } else {
                    pages.add(new ReportPage(page, "", "UNREADABLE", null));
                }
            }
            return pages;
        }
    }

    private String extractFromDocx(InputStream stream) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(stream)) {
            StringBuilder textBuilder = new StringBuilder();
            for (var element : doc.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    textBuilder.append(paragraph.getText()).append('\n');
                } else if (element instanceof XWPFTable table) {
                    for (var row : table.getRows()) {
                        for (var cell : row.getTableCells()) textBuilder.append(cell.getText()).append(" | ");
                        textBuilder.append('\n');
                        if (textBuilder.length() > MAX_EXTRACTABLE_LENGTH) throw new ReportExtractionException("Report exceeds supported text length");
                    }
                }
                if (textBuilder.length() > MAX_EXTRACTABLE_LENGTH) throw new ReportExtractionException("Report exceeds supported text length");
            }
            String text = textBuilder.toString();
            if (text.isBlank()) {
                throw new ReportExtractionException(
                        "DOCX contains no extractable text. " +
                        "The document may be empty or contain only images/tables.");
            }

            log.debug("POI extracted {} chars from DOCX ({} paragraphs)",
                    text.length(), doc.getParagraphs().size());
            return text;
        }
    }

    private String extractFromTxt(InputStream stream) throws IOException {
        byte[] bytes = stream.readNBytes(MAX_EXTRACTABLE_LENGTH * 4 + 1);
        if (bytes.length > MAX_EXTRACTABLE_LENGTH * 4) {
            throw new ReportExtractionException("Text file exceeds supported length");
        }
        if (bytes.length == 0) {
            throw new ReportExtractionException("TXT file is empty.");
        }
        String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        log.debug("Read {} chars from TXT file", text.length());
        return text;
    }

    // ── Text cleaning ────────────────────────────────────────────────────

    private String clean(String raw) {
        return raw
                .replaceAll("\\r\\n", "\n")
                .replaceAll("\\r", "\n")
                .replaceAll("\\n{3,}", "\n\n")
                .replaceAll("\\f", "\n")
                .replaceAll("\\x00", "")
                .replaceAll("[ \\t]{2,}", " ")
                .trim();
    }

    // ── Custom exception ─────────────────────────────────────────────────

    public static class ReportExtractionException extends RuntimeException {
        private final boolean retryable;
        public ReportExtractionException(String message) { this(message, false); }
        public ReportExtractionException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }
        public boolean isRetryable() { return retryable; }
    }
}

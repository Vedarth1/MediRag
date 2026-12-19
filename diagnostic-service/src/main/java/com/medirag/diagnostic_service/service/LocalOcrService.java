package com.medirag.diagnostic_service.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

/** Local, bounded OCR. Confidence describes recognition quality only. */
@Service
public class LocalOcrService {
    @Value("${rag.ocr-command:tesseract}") private String executable = "tesseract";
    public record Result(String text, Double confidence) {
        public boolean readable() { return text.length() >= 15 && confidence != null && confidence >= 70; }
    }

    public static BufferedImage decode(InputStream stream) throws IOException {
        try (var in = new javax.imageio.stream.MemoryCacheImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("Unsupported image");
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > 8192 || height > 8192 || (long) width * height > 24_000_000)
                    throw new IOException("Image dimensions exceed limit");
                return reader.read(0);
            } finally { reader.dispose(); }
        }
    }

    public Result recognize(BufferedImage original) {
        double scale = Math.min(1, 2400.0 / Math.max(original.getWidth(), original.getHeight()));
        BufferedImage image = new BufferedImage(Math.max(1,(int)(original.getWidth()*scale)),
                Math.max(1,(int)(original.getHeight()*scale)), BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        graphics.setColor(Color.WHITE); graphics.fillRect(0,0,image.getWidth(),image.getHeight());
        graphics.drawImage(original,0,0,image.getWidth(),image.getHeight(),null); graphics.dispose();
        Result best = run(image);
        for (int turn = 0; turn < 3 && !best.readable(); turn++) {
            image = rotate(image);
            Result candidate = run(image);
            if (candidate.readable() || score(candidate) > score(best)) best = candidate;
        }
        return best;
    }

    private double score(Result r) { return r.confidence() == null ? 0 : r.confidence() * Math.min(r.text().length(), 100); }

    private static BufferedImage rotate(BufferedImage original) {
        BufferedImage rotated = new BufferedImage(original.getHeight(), original.getWidth(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = rotated.createGraphics();
        g.translate(rotated.getWidth(), 0); g.rotate(Math.PI / 2); g.drawImage(original,0,0,null); g.dispose();
        return rotated;
    }

    private Result run(BufferedImage image) {
        Path directory = null;
        Process process = null;
        try {
            directory = Files.createTempDirectory("medirag-ocr-");
            Path input = directory.resolve("input.png"), output = directory.resolve("result.tsv");
            ImageIO.write(image, "png", input.toFile());
            process = new ProcessBuilder(executable, "stdin", "stdout", "-l", "eng", "--psm", "6", "tsv")
                    .redirectInput(input.toFile()).redirectOutput(output.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                throw new IOException("OCR timeout");
            }
            if (process.exitValue() != 0 || Files.size(output) > 512_000) throw new IOException("OCR unavailable");
            return parse(Files.readString(output));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ReportTextExtractionService.ReportExtractionException("OCR interrupted", true);
        } catch (IOException e) {
            throw new ReportTextExtractionService.ReportExtractionException("OCR unavailable", true);
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            if (directory != null) {
                try { Files.deleteIfExists(directory.resolve("input.png")); Files.deleteIfExists(directory.resolve("result.tsv")); Files.deleteIfExists(directory); }
                catch (IOException ignored) { /* container temporary storage has a bounded lifecycle */ }
            }
        }
    }

    static Result parse(String tsv) {
        StringBuilder text = new StringBuilder();
        String lineId = "";
        double total = 0; int words = 0;
        for (String line : tsv.split("\\R")) {
            String[] fields = line.split("\\t", 12);
            if (fields.length != 12 || !fields[0].equals("5") || fields[11].isBlank()) continue;
            double confidence = Double.parseDouble(fields[10]);
            if (!Double.isFinite(confidence) || confidence < 0 || confidence > 100) continue;
            String next = String.join(":", fields[1], fields[2], fields[3], fields[4]);
            if (!text.isEmpty()) text.append(next.equals(lineId) ? " " : "\n");
            String word = fields[11].strip();
            if (word.codePoints().anyMatch(Character::isDigit) && confidence < 85) word = "[unreadable]";
            text.append(word); lineId = next;
            total += confidence; words++;
        }
        return new Result(text.toString(), words == 0 ? null : total/words);
    }
}

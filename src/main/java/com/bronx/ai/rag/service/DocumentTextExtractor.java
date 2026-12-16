package com.bronx.ai.rag.service;

import com.bronx.ai.common.util.KhmerTextNormalizer;
import com.bronx.ai.rag.entity.AiDocument;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Extracts normalized plain text from uploaded policy documents (PDF, DOCX, TXT, MD)
 * using Spring AI's {@link TikaDocumentReader}.
 */
@Component
public class DocumentTextExtractor {

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("pdf", "docx", "txt", "md");
    private static final Set<String> SUPPORTED_MIME_TYPES = Set.of(
            "application/pdf",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "text/plain",
            "text/markdown"
    );

    public record ExtractedFile(
            String resolvedTitle,
            AiDocument.DocumentSourceType sourceType,
            String originalFilename,
            String extractedText
    ) {}

    public ExtractedFile extract(MultipartFile file, String optionalTitle) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty");
        }

        String originalFilename = sanitizeFilename(file.getOriginalFilename());
        String extension = extractExtension(originalFilename);
        String contentType = file.getContentType() == null
                ? ""
                : file.getContentType().toLowerCase(Locale.ROOT);

        if (!isSupported(extension, contentType)) {
            throw new IllegalArgumentException(
                    "Unsupported file type. Allowed formats: PDF (.pdf), Word (.docx), Text (.txt, .md)");
        }

        AiDocument.DocumentSourceType sourceType = resolveSourceType(extension, contentType);

        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (IOException ex) {
            throw new IllegalArgumentException("Failed to read uploaded file bytes", ex);
        }

        String text;
        try {
            ByteArrayResource resource = new ByteArrayResource(bytes) {
                @Override
                public String getFilename() {
                    return originalFilename;
                }
            };
            TikaDocumentReader reader = new TikaDocumentReader(resource);
            List<Document> docs = reader.get();
            String rawText = docs.stream()
                    .map(Document::getText)
                    .filter(t -> t != null && !t.isBlank())
                    .collect(Collectors.joining("\n\n"));
            text = KhmerTextNormalizer.normalize(rawText);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Unable to extract text from uploaded file: " + originalFilename, ex);
        }

        if (text.isBlank()) {
            throw new IllegalArgumentException(
                    "Uploaded file contains no extractable text (if PDF, ensure it uses Unicode text and is not scanned/image-only): "
                            + originalFilename);
        }

        String title = (optionalTitle != null && !optionalTitle.isBlank())
                ? optionalTitle.strip()
                : deriveTitleFromFilename(originalFilename);

        return new ExtractedFile(title, sourceType, originalFilename, text);
    }

    private static boolean isSupported(String extension, String contentType) {
        if (!extension.isEmpty()) {
            return SUPPORTED_EXTENSIONS.contains(extension);
        }
        return SUPPORTED_MIME_TYPES.contains(contentType);
    }

    private static AiDocument.DocumentSourceType resolveSourceType(String extension, String contentType) {
        if ("pdf".equals(extension) || "application/pdf".equals(contentType)) {
            return AiDocument.DocumentSourceType.PDF;
        }
        if ("docx".equals(extension)
                || "application/vnd.openxmlformats-officedocument.wordprocessingml.document".equals(contentType)) {
            return AiDocument.DocumentSourceType.DOCX;
        }
        return AiDocument.DocumentSourceType.TEXT;
    }

    private static String sanitizeFilename(String rawFilename) {
        if (rawFilename == null || rawFilename.isBlank()) {
            return "document";
        }
        String normalized = rawFilename.replace('\\', '/');
        int lastSlash = normalized.lastIndexOf('/');
        String base = (lastSlash >= 0) ? normalized.substring(lastSlash + 1) : normalized;
        return base.isBlank() ? "document" : base.strip();
    }

    private static String extractExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0 || dot == filename.length() - 1) {
            return "";
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String deriveTitleFromFilename(String filename) {
        int dot = filename.lastIndexOf('.');
        String stem = (dot > 0) ? filename.substring(0, dot) : filename;
        return stem.length() > 255 ? stem.substring(0, 255) : stem;
    }
}

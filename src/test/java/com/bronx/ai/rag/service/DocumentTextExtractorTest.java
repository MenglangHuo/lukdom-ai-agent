package com.bronx.ai.rag.service;

import com.bronx.ai.rag.entity.AiDocument;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DocumentTextExtractorTest {

    private final DocumentTextExtractor extractor = new DocumentTextExtractor();

    @Test
    void extractsTextFromRealPdfUpload() throws Exception {
        byte[] pdfBytes = createPdf("All company refunds require manager sign-off within 14 days.");
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "refund-policy-v1.pdf",
                "application/pdf",
                pdfBytes
        );

        DocumentTextExtractor.ExtractedFile result = extractor.extract(file, null);

        assertThat(result.sourceType()).isEqualTo(AiDocument.DocumentSourceType.PDF);
        assertThat(result.resolvedTitle()).isEqualTo("refund-policy-v1");
        assertThat(result.extractedText()).contains("company refunds require manager sign-off");
    }

    @Test
    void extractsTextFromRealDocxUpload() throws Exception {
        byte[] docxBytes = createDocx("Warehouse inventory audits execute every night at 02:00 UTC.");
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "warehouse-sop.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                docxBytes
        );

        DocumentTextExtractor.ExtractedFile result = extractor.extract(file, "Custom Warehouse SOP");

        assertThat(result.sourceType()).isEqualTo(AiDocument.DocumentSourceType.DOCX);
        assertThat(result.resolvedTitle()).isEqualTo("Custom Warehouse SOP");
        assertThat(result.extractedText()).contains("Warehouse inventory audits execute every night");
    }

    @Test
    void extractsAndNormalizesKhmerMixedDocxPolicyUpload() throws Exception {
        byte[] docxBytes = createDocx(
                "គោលការណ៍\u200B\u200Bសងប្រាក់ (Refund Policy): សម្រាប់ SKU-200 ត្រូវ\u00A0មាន Invoice ដើម។");
        MockMultipartFile file = new MockMultipartFile(
                "file",
                "គោលការណ៍សងប្រាក់.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                docxBytes
        );

        DocumentTextExtractor.ExtractedFile result = extractor.extract(file, null);

        assertThat(result.sourceType()).isEqualTo(AiDocument.DocumentSourceType.DOCX);
        assertThat(result.resolvedTitle()).isEqualTo("គោលការណ៍សងប្រាក់");
        assertThat(result.extractedText())
                .contains("គោលការណ៍\u200Bសងប្រាក់ (Refund Policy)")
                .doesNotContain("\u200B\u200B")
                .doesNotContain("\u00A0");
    }

    @Test
    void rejectsEmptyUnsupportedOrBlankFiles() {
        MockMultipartFile empty = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        assertThatThrownBy(() -> extractor.extract(empty, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty");

        MockMultipartFile exe = new MockMultipartFile(
                "file", "malware.exe", "application/octet-stream", "MZ".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> extractor.extract(exe, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Unsupported file type");

        MockMultipartFile blankTxt = new MockMultipartFile(
                "file", "blank.txt", "text/plain", "   \n ".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> extractor.extract(blankTxt, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("no extractable text");
    }

    private static byte[] createPdf(String text) throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] createDocx(String text) throws Exception {
        try (XWPFDocument doc = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            XWPFParagraph p = doc.createParagraph();
            XWPFRun run = p.createRun();
            run.setText(text);
            doc.write(out);
            return out.toByteArray();
        }
    }
}

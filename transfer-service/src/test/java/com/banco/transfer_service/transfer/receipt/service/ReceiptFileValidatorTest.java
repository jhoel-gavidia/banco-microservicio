package com.banco.transfer_service.transfer.receipt.service;

import com.banco.transfer_service.transfer.receipt.exception.ReceiptInvalidFileException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReceiptFileValidatorTest {

    private final ReceiptFileValidator validator = new ReceiptFileValidator();

    @Test
    void validate_acceptsPdfAndSanitizesFilename() {
        byte[] content = minimalPdf();
        MockMultipartFile file = new MockMultipartFile(
                "file", "../../evil receipt.pdf", "application/pdf", content
        );

        ReceiptFileValidator.ValidatedReceiptFile validated = validator.validate(file, 5 * 1024 * 1024);

        assertThat(validated.contentType()).isEqualTo("application/pdf");
        assertThat(validated.originalFilename()).isEqualTo("evil_receipt.pdf");
        assertThat(validated.storageFilename()).startsWith("receipt-").endsWith(".pdf").doesNotContain("..");
        assertThat(validated.sha256Hex()).hasSize(64);
        assertThat(validated.sizeBytes()).isEqualTo(content.length);
    }

    @Test
    void validate_acceptsPng() {
        MockMultipartFile file = new MockMultipartFile("file", "ok.png", "image/png", minimalPng());

        ReceiptFileValidator.ValidatedReceiptFile validated = validator.validate(file, 5 * 1024 * 1024);

        assertThat(validated.contentType()).isEqualTo("image/png");
    }

    @Test
    void validate_acceptsJpeg() {
        MockMultipartFile file = new MockMultipartFile("file", "ok.jpg", "image/jpeg", minimalJpeg());

        ReceiptFileValidator.ValidatedReceiptFile validated = validator.validate(file, 5 * 1024 * 1024);

        assertThat(validated.contentType()).isEqualTo("image/jpeg");
    }

    @Test
    void validate_rejectsUnsupportedType() {
        MockMultipartFile file = new MockMultipartFile(
                "file", "bad.txt", "text/plain", "hello".getBytes(StandardCharsets.UTF_8)
        );

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("not supported");
    }

    @Test
    void validate_rejectsMismatchedContentType() {
        MockMultipartFile file = new MockMultipartFile("file", "bad.pdf", "image/png", minimalPdf());

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void validate_rejectsMissingContentType() {
        MockMultipartFile file = new MockMultipartFile("file", "bad.pdf", null, minimalPdf());

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("does not match");
    }

    @Test
    void validate_rejectsOversizedFile() {
        MockMultipartFile file = new MockMultipartFile("file", "big.pdf", "application/pdf", minimalPdf());

        assertThatThrownBy(() -> validator.validate(file, 4))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("exceeds");
    }

    @Test
    void validate_rejectsPdfWithActiveContent() {
        byte[] pdf = "%PDF-1.4\n1 0 obj << /OpenAction 2 0 R >> endobj\n%%EOF".getBytes(StandardCharsets.ISO_8859_1);
        MockMultipartFile file = new MockMultipartFile("file", "bad.pdf", "application/pdf", pdf);

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("active content");
    }

    @Test
    void validate_rejectsMalformedPng() {
        byte[] png = new byte[] {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 1, 2};
        MockMultipartFile file = new MockMultipartFile("file", "bad.png", "image/png", png);

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class)
                .hasMessageContaining("malformed");
    }

    @Test
    void validate_rejectsPolyglotPdfStartingAsZip() {
        byte[] bytes = minimalPdf();
        bytes[0] = 'P'; bytes[1] = 'K'; bytes[2] = 3; bytes[3] = 4; bytes[4] = '-';
        MockMultipartFile file = new MockMultipartFile("file", "polyglot.pdf", "application/pdf", bytes);

        assertThatThrownBy(() -> validator.validate(file, 5 * 1024 * 1024))
                .isInstanceOf(ReceiptInvalidFileException.class);
    }

    private static byte[] minimalPdf() {
        return "%PDF-1.4\n1 0 obj\n<<>>\nendobj\ntrailer\n<<>>\n%%EOF".getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] minimalPng() {
        // PNG signature + IHDR chunk type + IEND marker at end (minimal structural fixture)
        byte[] bytes = new byte[] {
                (byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 13, 'I', 'H', 'D', 'R',
                0, 0, 0, 1, 0, 0, 0, 1,
                8, 2, 0, 0, 0,
                0, 0, 0, 0, 'I', 'E', 'N', 'D'
        };
        return bytes;
    }

    private static byte[] minimalJpeg() {
        return new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x00, 0x10, (byte) 0xFF, (byte) 0xD9};
    }
}

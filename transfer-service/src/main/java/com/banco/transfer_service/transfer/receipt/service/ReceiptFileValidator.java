package com.banco.transfer_service.transfer.receipt.service;

import com.banco.transfer_service.transfer.receipt.exception.ReceiptInvalidFileException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Component
public class ReceiptFileValidator {

    private static final int MAX_FILENAME = 120;
    private static final int SNIFF_BYTES = 8192;
    private static final Set<String> SUSPICIOUS_PDF_TOKENS = Set.of(
            "/js", "/javascript", "/aa", "/openaction", "/launch", "/embeddedfile", "/richmedia", "/xrefstream"
    );

    public ValidatedReceiptFile validate(MultipartFile file, long maxFileSizeBytes) {
        if (file == null || file.isEmpty()) {
            throw new ReceiptInvalidFileException("Receipt file is required");
        }
        if (file.getSize() <= 0 || file.getSize() > maxFileSizeBytes) {
            throw new ReceiptInvalidFileException("Receipt file exceeds the allowed size");
        }

        String sanitizedFilename = sanitizeFilename(file.getOriginalFilename());
        DigestResult digestResult = digest(file, maxFileSizeBytes);
        if (digestResult.size() != file.getSize()) {
            throw new ReceiptInvalidFileException("Receipt file size could not be validated");
        }

        DetectedContent detected = detect(digestResult.bytes());
        if (detected == null) {
            throw new ReceiptInvalidFileException("Receipt file type is not supported");
        }

        String contentType = normalizeContentType(file.getContentType());
        if (contentType == null || !detected.allowedClientContentTypes().contains(contentType)) {
            throw new ReceiptInvalidFileException("Receipt content type does not match file content");
        }

        validateStructure(detected, digestResult.bytes());

        String storageFilename = "receipt-" + digestResult.sha256Hex().substring(0, 16) + "." + detected.extension();
        return new ValidatedReceiptFile(
                digestResult.sha256Hex(),
                detected.contentType(),
                sanitizedFilename,
                storageFilename,
                digestResult.size()
        );
    }

    private DigestResult digest(MultipartFile file, long maxFileSizeBytes) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteArrayOutputStream copy = new ByteArrayOutputStream((int) Math.min(file.getSize(), maxFileSizeBytes));
            long total = 0;
            try (InputStream raw = file.getInputStream();
                 DigestInputStream input = new DigestInputStream(raw, digest)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    total += read;
                    if (total > maxFileSizeBytes) {
                        throw new ReceiptInvalidFileException("Receipt file exceeds the allowed size");
                    }
                    copy.write(buffer, 0, read);
                }
            }
            return new DigestResult(HexFormat.of().formatHex(digest.digest()), total, copy.toByteArray());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is not available", ex);
        } catch (IOException ex) {
            throw new ReceiptInvalidFileException("Receipt file could not be read");
        }
    }

    private static String sanitizeFilename(String originalFilename) {
        String name = Objects.requireNonNullElse(originalFilename, "receipt");
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\r\\n\\t\\u0000]", "");
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        name = name.replaceAll("_+", "_");
        name = name.replaceAll("^\\.+", "");
        name = name.replaceAll("\\.+$", "");
        if (name.isBlank()) {
            name = "receipt";
        }
        if (name.length() > MAX_FILENAME) {
            name = name.substring(0, MAX_FILENAME);
        }
        return name;
    }

    private static String normalizeContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        String normalized = contentType.toLowerCase(Locale.ROOT).trim();
        int semicolon = normalized.indexOf(';');
        if (semicolon >= 0) {
            normalized = normalized.substring(0, semicolon).trim();
        }
        return normalized;
    }

    private static DetectedContent detect(byte[] bytes) {
        if (isPdf(bytes)) {
            return new DetectedContent("application/pdf", "pdf", Set.of("application/pdf"));
        }
        if (isPng(bytes)) {
            return new DetectedContent("image/png", "png", Set.of("image/png"));
        }
        if (isJpeg(bytes)) {
            return new DetectedContent("image/jpeg", "jpg", Set.of("image/jpeg", "image/jpg"));
        }
        return null;
    }

    private static void validateStructure(DetectedContent detected, byte[] bytes) {
        switch (detected.extension()) {
            case "pdf" -> validatePdf(bytes);
            case "png" -> validatePng(bytes);
            case "jpg" -> validateJpeg(bytes);
            default -> throw new ReceiptInvalidFileException("Receipt file type is not supported");
        }
    }

    private static void validatePdf(byte[] bytes) {
        String header = new String(bytes, 0, Math.min(bytes.length, SNIFF_BYTES), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        String tail = new String(bytes, Math.max(0, bytes.length - SNIFF_BYTES), Math.min(bytes.length, SNIFF_BYTES), StandardCharsets.ISO_8859_1).toLowerCase(Locale.ROOT);
        if (!tail.contains("%%eof")) {
            throw new ReceiptInvalidFileException("Receipt PDF is malformed");
        }
        String full = header + "\n" + tail;
        for (String token : SUSPICIOUS_PDF_TOKENS) {
            if (full.contains(token)) {
                throw new ReceiptInvalidFileException("Receipt PDF contains unsupported active content");
            }
        }
        // basic polyglot guard: PDF must not also start as executable/archive signature
        if (isPng(bytes) || isJpeg(bytes) || startsWith(bytes, new byte[] {'P', 'K', 3, 4}) || startsWith(bytes, new byte[] {0x7F, 'E', 'L', 'F'})) {
            throw new ReceiptInvalidFileException("Receipt file content is ambiguous");
        }
    }

    private static void validatePng(byte[] bytes) {
        // PNG signature + IHDR chunk type at offset 12 and IEND marker present at end
        if (bytes.length < 24) {
            throw new ReceiptInvalidFileException("Receipt PNG is malformed");
        }
        if (!(bytes[12] == 'I' && bytes[13] == 'H' && bytes[14] == 'D' && bytes[15] == 'R')) {
            throw new ReceiptInvalidFileException("Receipt PNG is malformed");
        }
        String tail = new String(bytes, Math.max(0, bytes.length - 32), Math.min(bytes.length, 32), StandardCharsets.ISO_8859_1);
        if (!tail.contains("IEND")) {
            throw new ReceiptInvalidFileException("Receipt PNG is malformed");
        }
    }

    private static void validateJpeg(byte[] bytes) {
        // JPEG SOI present (checked) and EOI marker at end
        if (bytes.length < 4) {
            throw new ReceiptInvalidFileException("Receipt JPEG is malformed");
        }
        int last = bytes.length - 1;
        if (!((bytes[last - 1] & 0xFF) == 0xFF && (bytes[last] & 0xFF) == 0xD9)) {
            throw new ReceiptInvalidFileException("Receipt JPEG is malformed");
        }
    }

    private static boolean isPdf(byte[] bytes) {
        return bytes.length >= 5
                && bytes[0] == '%' && bytes[1] == 'P' && bytes[2] == 'D' && bytes[3] == 'F' && bytes[4] == '-';
    }

    private static boolean isPng(byte[] bytes) {
        return bytes.length >= 8
                && (bytes[0] & 0xFF) == 0x89
                && bytes[1] == 0x50
                && bytes[2] == 0x4E
                && bytes[3] == 0x47
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A;
    }

    private static boolean isJpeg(byte[] bytes) {
        return bytes.length >= 3
                && (bytes[0] & 0xFF) == 0xFF
                && (bytes[1] & 0xFF) == 0xD8
                && (bytes[2] & 0xFF) == 0xFF;
    }

    private static boolean startsWith(byte[] bytes, byte[] prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (bytes[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }

    private record DigestResult(String sha256Hex, long size, byte[] bytes) {
    }

    private record DetectedContent(String contentType, String extension, Set<String> allowedClientContentTypes) {
    }

    public record ValidatedReceiptFile(
            String sha256Hex,
            String contentType,
            String originalFilename,
            String storageFilename,
            long sizeBytes
    ) {
    }
}

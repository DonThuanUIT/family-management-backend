package com.familyfund.core.backup.archive;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Reads and writes the gzip-compressed JSON body that {@link AesGcmArchiveCipher} seals (US-74).
 *
 * <p>The plaintext body is {@code {"manifest": {...}, "tables": {"members": [ {...}, ... ]}}}, both objects built as
 * {@link LinkedHashMap}s so the byte sequence is stable across runs. Integrity is NOT checked here: the digests of the
 * plaintext body and of the encrypted file are stored on the backup row, so the caller verifies bytes it already has
 * instead of re-serialising the document (JSON numbers such as {@code 3000000.00} do not round-trip byte for byte, and
 * a checksum that cannot be reproduced is worse than none). What this class does enforce is structure: the manifest
 * must exist, the format and schema version must be understood.</p>
 *
 * <p>Uses the application's {@link ObjectMapper} (Jackson 3 on Spring Boot 4), which already knows how to write
 * {@code Instant}s and {@code BigDecimal}s the way the rest of the API does.</p>
 */
@Component
public final class BackupArchiveCodec {

    public static final long DEFAULT_MAX_UNCOMPRESSED_BYTES = 512L * 1024 * 1024;

    private final ObjectMapper mapper;

    public BackupArchiveCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * Serialises the archive into the compact JSON body (not yet compressed, not yet encrypted).
     */
    public byte[] writeBody(BackupArchive.Manifest manifest, Map<String, List<Map<String, Object>>> tables) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("manifest", manifest);
        root.put("tables", tables);
        try {
            return mapper.writeValueAsBytes(root);
        } catch (RuntimeException e) {
            throw new AesGcmArchiveCipher.BackupException("Không thể tạo nội dung bản sao lưu", e);
        }
    }

    public byte[] gzip(byte[] body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, body.length / 4));
        try (GZIPOutputStream gzip = new GZIPOutputStream(out)) {
            gzip.write(body);
        } catch (IOException e) {
            throw new AesGcmArchiveCipher.BackupException("Không thể nén bản sao lưu", e);
        }
        return out.toByteArray();
    }

    public byte[] gunzip(byte[] compressed) {
        return gunzip(compressed, DEFAULT_MAX_UNCOMPRESSED_BYTES);
    }

    public byte[] gunzip(byte[] compressed, long maxUncompressedBytes) {
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            long totalRead = 0L;
            int read;
            while ((read = in.read(buffer)) != -1) {
                totalRead += read;
                if (totalRead > maxUncompressedBytes) {
                    throw new AesGcmArchiveCipher.BackupException(
                            "Nội dung sau giải nén vượt quá giới hạn cho phép (" + maxUncompressedBytes + " byte)");
                }
                out.write(buffer, 0, read);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new AesGcmArchiveCipher.BackupException("Tệp sao lưu không phải gzip hợp lệ hoặc đã bị hỏng", e);
        }
    }

    /**
     * Parses an archive body, checking structure, format and schema version.
     */
    @SuppressWarnings("unchecked")
    public BackupArchive readBody(byte[] body) {
        Map<String, Object> root;
        try {
            root = mapper.readValue(new String(body, StandardCharsets.UTF_8), Map.class);
        } catch (RuntimeException e) {
            throw new AesGcmArchiveCipher.BackupException("Nội dung bản sao lưu không phải JSON hợp lệ", e);
        }

        Object manifestNode = root.get("manifest");
        Object tablesNode = root.get("tables");
        if (!(manifestNode instanceof Map<?, ?> rawManifest) || !(tablesNode instanceof Map<?, ?> rawTables)) {
            throw new AesGcmArchiveCipher.BackupException("Bản sao lưu thiếu phần 'manifest' hoặc 'tables'");
        }

        BackupArchive.Manifest manifest = mapper.convertValue(rawManifest, BackupArchive.Manifest.class);
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawTables.entrySet()) {
            String name = String.valueOf(entry.getKey());
            List<?> rows = (List<?>) entry.getValue();
            List<Map<String, Object>> typedRows = new java.util.ArrayList<>(rows.size());
            for (Object row : rows) {
                typedRows.add((Map<String, Object>) row);
            }
            tables.put(name, typedRows);
        }

        if (manifest.archiveFormat() == null || !BackupArchive.ARCHIVE_FORMAT.equals(manifest.archiveFormat())) {
            throw new AesGcmArchiveCipher.BackupException(
                    "Định dạng bản sao lưu không được hỗ trợ: " + manifest.archiveFormat());
        }
        if (manifest.schemaVersion() == null
                || !BackupArchive.SCHEMA_VERSION.equals(manifest.schemaVersion())) {
            throw new AesGcmArchiveCipher.BackupException(
                    "Phiên bản lược đồ bản sao lưu không được hỗ trợ: " + manifest.schemaVersion());
        }

        return new BackupArchive(manifest, tables);
    }
}
package com.familyfund.core.backup.dto;

/**
 * Encrypted archive served for download (US-74). The bytes are exactly what is on disk — the file the operator
 * keeps off-site for a real disaster recovery.
 */
public record BackupArtifact(
        byte[] content,
        String fileName,
        String contentType,
        String sha256Digest
) {

    public static final String CONTENT_TYPE = "application/octet-stream";
}
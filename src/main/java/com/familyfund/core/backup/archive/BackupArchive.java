package com.familyfund.core.backup.archive;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Parsed, decrypted content of a US-74 backup archive.
 *
 * <p>{@code manifest} is the metadata written at backup time; {@code tables} holds the rows of every table,
 * keyed by table name, in the exact column shape of {@code public.<table>} so the recovery rehearsal can reload
 * them with {@code json_populate_recordset(NULL::public.<table>, ...)}.</p>
 */
public record BackupArchive(
        Manifest manifest,
        Map<String, List<Map<String, Object>>> tables
) {

    /** Format constants shared by writer, reader and the recovery rehearsal. */
    public static final String ARCHIVE_FORMAT = "JSON_GZ";
    public static final String SCHEMA_VERSION = "1";

    /**
     * Archive header. Everything needed to decide whether the archive may be trusted and where it came from.
     *
     * <p>There is deliberately no checksum field here: the integrity digests (plaintext body and encrypted file) live
     * in {@code database_backup_runs}, because a digest embedded in the document that carries it cannot be verified
     * without re-serialising the document — and JSON number formatting does not round-trip byte for byte.</p>
     */
    public record Manifest(
            String archiveFormat,
            String schemaVersion,
            Instant takenAt,
            String databaseProduct,
            int tableCount,
            long rowCount,
            List<TableInfo> tables,
            LedgerChain ledger
    ) {
    }

    /** Per-table row count, so a reload can be compared row by row without re-reading the manifest. */
    public record TableInfo(String name, long rowCount) {
    }

    /**
     * Snapshot of the SHA-256 hash chain at backup time. {@code brokenLinks} is not expected to be non-zero;
     * when it is, the archive is kept but flagged, and the recovery rehearsal refuses to pass.
     */
    public record LedgerChain(long entryCount, int clanCount, List<ClanChain> clans, long brokenLinks) {
        public boolean valid() {
            return brokenLinks == 0;
        }
    }

    /** Tail of one clan's chain: which row is the head, and where it starts/ends in time. */
    public record ClanChain(
            String clanId,
            long entryCount,
            String headTransactionId,
            String headHash,
            Instant firstEntryAt,
            Instant lastEntryAt,
            long brokenLinks
    ) {
    }
}
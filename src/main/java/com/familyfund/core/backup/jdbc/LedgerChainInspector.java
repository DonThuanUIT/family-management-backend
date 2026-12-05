package com.familyfund.core.backup.jdbc;

import com.familyfund.core.backup.archive.BackupArchive;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Inspects the SHA-256 hash chain of {@code immutable_ledgers} per clan (US-74, NFR-01).
 *
 * <p>The chain is validated structurally, not cryptographically: for every clan, row 1 must link to
 * {@code GENESIS} and row <i>n</i> must carry {@code previous_hash = record_hash} of row <i>n-1</i>. That is the
 * correct check for a backup/recovery path, because:</p>
 *
 * <ul>
 *   <li>{@code record_hash} itself cannot drift after the fact — V34 blocks UPDATE, DELETE and TRUNCATE on the
 *       table, and the column has a {@code ^[0-9a-f]{64}$} check constraint;</li>
 *   <li>therefore corruption can only appear as a <i>broken link</i> (a missing/reordered row) or a changed head,
 *       which is exactly what the window query detects;</li>
 *   <li>recomputing every hash would duplicate the canonical payload rules of the V34 trigger in Java, and a
 *       divergence between the two copies would be a far worse bug than the one it guards against.</li>
 * </ul>
 *
 * <p>Full cryptographic recomputation of a clan's chain remains available through the existing
 * {@code GET /api/v1/ledger/verify-integrity} endpoint (US-61).</p>
 */
@Component
public class LedgerChainInspector {

    private final JdbcTemplate jdbcTemplate;

    public LedgerChainInspector(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Snapshot of every clan's chain: entry count, head, time span and number of broken links.
     */
    public BackupArchive.LedgerChain inspect() {
        List<BackupArchive.ClanChain> clans = new ArrayList<>();
        long brokenTotal = 0L;
        long entriesTotal = 0L;

        for (Map<String, Object> row : jdbcTemplate.queryForList(CHAIN_SQL)) {
            String clanId = String.valueOf(row.get("clan_id"));
            long entries = ((Number) row.get("entry_count")).longValue();
            long broken = ((Number) row.get("broken_links")).longValue();
            clans.add(new BackupArchive.ClanChain(
                    clanId,
                    entries,
                    (String) row.get("head_transaction_id"),
                    (String) row.get("head_hash"),
                    toInstant(row.get("first_entry_at")),
                    toInstant(row.get("last_entry_at")),
                    broken));
            brokenTotal += broken;
            entriesTotal += entries;
        }

        return new BackupArchive.LedgerChain(entriesTotal, clans.size(), clans, brokenTotal);
    }

    /**
     * The current head of one clan's chain, or {@code null} for an empty chain.
     */
    public BackupArchive.ClanChain inspectClan(String clanId) {
        return inspect().clans().stream()
                .filter(chain -> chain.clanId().equals(clanId))
                .findFirst()
                .orElse(new BackupArchive.ClanChain(clanId, 0L, null, null, null, null, 0L));
    }

    /**
     * True when the live chain still contains the archived head as one of its rows — i.e. the database has only
     * grown since the backup, which is the normal case for a disaster-recovery rehearsal.
     */
    public boolean containsEntry(String clanId, String transactionId) {
        if (transactionId == null) {
            return true;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM immutable_ledgers WHERE clan_id = ? AND transaction_id = ?",
                Integer.class, clanId, transactionId);
        return count != null && count > 0;
    }

    /**
     * Per-clan head hashes, ready to be stored in {@code database_backup_runs.ledger_heads}.
     */
    public Map<String, String> headHashes(BackupArchive.LedgerChain chain) {
        Map<String, String> heads = new LinkedHashMap<>();
        for (BackupArchive.ClanChain clan : chain.clans()) {
            heads.put(clan.clanId(), clan.headHash());
        }
        return heads;
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        if (value instanceof OffsetDateTime offsetDateTime) {
            return offsetDateTime.toInstant();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return Instant.parse(String.valueOf(value));
    }

    /**
     * One pass over the ledger: row number inside its clan, the previous row's hash, and the head of the clan.
     */
    private static final String CHAIN_SQL = """
            WITH ordered AS (
                SELECT clan_id,
                       transaction_id,
                       previous_hash,
                       record_hash,
                       created_at,
                       ROW_NUMBER() OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id) AS rn,
                       LAG(record_hash) OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id)
                           AS previous_record_hash
                FROM immutable_ledgers
            )
            SELECT clan_id,
                   COUNT(*) AS entry_count,
                   COUNT(*) FILTER (
                       WHERE (rn = 1 AND previous_hash <> 'GENESIS')
                          OR (rn > 1 AND previous_hash IS DISTINCT FROM previous_record_hash)
                   ) AS broken_links,
                   (ARRAY_AGG(record_hash ORDER BY rn DESC))[1] AS head_hash,
                   (ARRAY_AGG(transaction_id ORDER BY rn DESC))[1] AS head_transaction_id,
                   MIN(created_at) AS first_entry_at,
                   MAX(created_at) AS last_entry_at
            FROM ordered
            GROUP BY clan_id
            ORDER BY clan_id
            """;
}
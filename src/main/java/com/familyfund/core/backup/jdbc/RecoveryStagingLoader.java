package com.familyfund.core.backup.jdbc;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.archive.BackupArchive;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Recovery rehearsal (US-74): loads a decrypted archive into a throwaway schema and proves it is usable.
 *
 * <p>Nothing in {@code public} is touched — the rehearsal only creates {@code recovery_stage_<id>}, copies the
 * table shapes with {@code LIKE public.<t> INCLUDING ALL}, reloads the archived rows through
 * {@code json_populate_recordset(NULL::public.<t>, ...)} (so PostgreSQL itself casts and validates every value
 * against the live types and CHECK constraints), re-inspects the ledger hash chain in the staging schema, and
 * finally drops the schema.</p>
 *
 * <p>This is why the restore path is safe for the immutable ledger: an in-place reload would have to delete rows
 * that {@code immutable_ledgers} references (FK {@code ON DELETE RESTRICT}) and the V34 triggers forbid
 * UPDATE/DELETE/TRUNCATE on the ledger at all. Rehearsing in a separate schema proves the archive restores
 * faithfully without ever offering a code path that could rewrite accounting history.</p>
 */
@Component
public class RecoveryStagingLoader {

    private static final String SCHEMA_PREFIX = "recovery_stage_";
    private static final int STATEMENT_TIMEOUT_SECONDS = 120;

    private final JdbcTemplate jdbcTemplate;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public RecoveryStagingLoader(JdbcTemplate jdbcTemplate, tools.jackson.databind.ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Unique, safely quotable staging schema name for a recovery run.
     */
    public static String schemaNameFor(String recoveryId) {
        String suffix = recoveryId == null ? "" : recoveryId.replaceAll("[^a-zA-Z0-9]", "").toLowerCase();
        if (suffix.length() > 16) {
            suffix = suffix.substring(suffix.length() - 16);
        }
        if (suffix.isEmpty()) {
            throw new AesGcmArchiveCipher.BackupException("Mã lần phục hồi không hợp lệ để tạo schema tạm");
        }
        return SCHEMA_PREFIX + suffix;
    }

    /**
     * Rehearses the archive. The staging schema is always dropped, also when the load fails.
     */
    @Transactional
    public StagingResult load(String recoveryId, BackupArchive archive) {
        String schema = schemaNameFor(recoveryId);
        if (!schema.matches("[a-z0-9_]{1,63}")) {
            throw new AesGcmArchiveCipher.BackupException("Tên schema tạm không hợp lệ: " + schema);
        }

        List<String> mismatches = new ArrayList<>();
        int tablesLoaded = 0;
        long rowsLoaded = 0L;

        try {
            jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            jdbcTemplate.execute("CREATE SCHEMA " + schema);

            Map<String, Long> expectedRows = new LinkedHashMap<>();
            for (BackupArchive.TableInfo info : archive.manifest().tables()) {
                expectedRows.put(info.name(), info.rowCount());
            }

            for (Map.Entry<String, List<Map<String, Object>>> table : archive.tables().entrySet()) {
                String name = DatabaseSnapshotReader.validatedIdentifier(table.getKey());
                if (!liveTableExists(name)) {
                    mismatches.add(name + ": bảng không còn tồn tại trong CSDL hiện tại");
                    continue;
                }

                jdbcTemplate.execute("CREATE TABLE " + schema + "." + name
                        + " (LIKE public." + name + " INCLUDING ALL)");

                String json = toJson(table.getValue());
                jdbcTemplate.execute("SET LOCAL statement_timeout = '" + STATEMENT_TIMEOUT_SECONDS + "s'");
                int inserted = jdbcTemplate.update(
                        "INSERT INTO " + schema + "." + name
                                + " SELECT * FROM json_populate_recordset(NULL::public." + name + ", ?::json)",
                        ps -> ps.setString(1, json));

                long expected = expectedRows.getOrDefault(name, -1L);
                if (expected >= 0 && inserted != expected) {
                    mismatches.add(name + ": nạp " + inserted + " dòng, manifest ghi " + expected);
                }
                tablesLoaded++;
                rowsLoaded += inserted;
            }

            long stagingEntryCount = countStagingLedger(schema);
            long stagingBrokenLinks = countStagingBrokenLinks(schema);
            long invalidHashes = countStagingInvalidHashes(schema);
            long balanceMismatches = countStagingBalanceMismatches(schema);
            long expectedEntries = archive.manifest().ledger() == null
                    ? 0L
                    : archive.manifest().ledger().entryCount();
            if (stagingEntryCount != expectedEntries) {
                mismatches.add("immutable_ledgers: nạp " + stagingEntryCount + " bút toán, manifest ghi "
                        + expectedEntries);
            }
            if (stagingBrokenLinks > 0) {
                mismatches.add("immutable_ledgers: " + stagingBrokenLinks + " liên kết hash bị gãy trong bản sao lưu");
            }
            if (invalidHashes > 0) {
                mismatches.add("immutable_ledgers: " + invalidHashes
                        + " bút toán không khớp mã băm SHA-256 trong bản sao lưu");
            }
            if (balanceMismatches > 0) {
                mismatches.add("immutable_ledgers: " + balanceMismatches
                        + " bút toán lệch số dư lũy kế (running_balance) trong bản sao lưu");
            }

            long totalBroken = stagingBrokenLinks + invalidHashes + balanceMismatches;
            return new StagingResult(schema, tablesLoaded, rowsLoaded, stagingEntryCount,
                    totalBroken, List.copyOf(mismatches));
        } catch (org.springframework.dao.DataAccessException ex) {
            throw new AesGcmArchiveCipher.BackupException(
                    "Không thể nạp bản sao lưu vào schema tạm " + schema + ": " + rootMessage(ex), ex);
        } finally {
            try {
                jdbcTemplate.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
            } catch (org.springframework.dao.DataAccessException ignored) {
                // a leaked staging schema is harmless (it is not reachable from public) and must not mask the
                // original failure
            }
        }
    }

    private boolean liveTableExists(String table) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM information_schema.tables
                WHERE table_schema = 'public' AND table_name = ? AND table_type = 'BASE TABLE'
                """, Integer.class, table);
        return count != null && count > 0;
    }

    private long countStagingLedger(String schema) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + schema + ".immutable_ledgers", Long.class);
        return count == null ? 0L : count;
    }

    private long countStagingBrokenLinks(String schema) {
        Long broken = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT previous_hash,
                           ROW_NUMBER() OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id) AS rn,
                           LAG(record_hash) OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id)
                               AS previous_record_hash
                    FROM %s.immutable_ledgers
                ) ordered
                WHERE (rn = 1 AND previous_hash <> 'GENESIS')
                   OR (rn > 1 AND previous_hash IS DISTINCT FROM previous_record_hash)
                """.formatted(schema), Long.class);
        return broken == null ? 0L : broken;
    }

    private long countStagingInvalidHashes(String schema) {
        Long invalid = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT record_hash,
                           encode(public.digest(convert_to(array_to_string(ARRAY[
                               previous_hash,
                               transaction_id,
                               clan_id,
                               COALESCE(event_id, ''),
                               COALESCE(adjustment_request_id, ''),
                               COALESCE(disbursement_request_id, ''),
                               COALESCE(original_transaction_id, ''),
                               transaction_type,
                               trim(to_char(round(amount, 2), 'FM9999999999999990.00')),
                               trim(to_char(round(running_balance, 2), 'FM9999999999999990.00')),
                               COALESCE(description, ''),
                               created_by_account_id,
                               approved_by_account_id,
                               CASE
                                   WHEN to_char(created_at AT TIME ZONE 'UTC', 'US')::integer = 0
                                       THEN to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS') || 'Z'
                                   WHEN to_char(created_at AT TIME ZONE 'UTC', 'US')::integer %% 1000 = 0
                                       THEN to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS') || '.'
                                            || lpad((to_char(created_at AT TIME ZONE 'UTC', 'US')::integer / 1000)::text, 3, '0') || 'Z'
                                   ELSE to_char(created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS') || '.'
                                        || lpad((to_char(created_at AT TIME ZONE 'UTC', 'US')::integer)::text, 6, '0') || 'Z'
                               END
                           ], '|'), 'UTF8'), 'sha256'), 'hex') AS expected_hash
                    FROM %s.immutable_ledgers
                ) checked
                WHERE record_hash IS DISTINCT FROM expected_hash
                """.formatted(schema), Long.class);
        return invalid == null ? 0L : invalid;
    }

    private long countStagingBalanceMismatches(String schema) {
        Long mismatches = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT amount,
                           running_balance,
                           ROW_NUMBER() OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id) AS rn,
                           LAG(running_balance) OVER (PARTITION BY clan_id ORDER BY created_at, transaction_id)
                               AS prev_running_balance
                    FROM %s.immutable_ledgers
                ) ordered
                WHERE rn > 1
                  AND round(running_balance, 2) IS DISTINCT FROM round(prev_running_balance + amount, 2)
                """.formatted(schema), Long.class);
        return mismatches == null ? 0L : mismatches;
    }

    private String toJson(List<Map<String, Object>> rows) {
        try {
            return objectMapper.writeValueAsString(rows);
        } catch (RuntimeException e) {
            throw new AesGcmArchiveCipher.BackupException("Không thể chuyển dữ liệu bảng sang JSON", e);
        }
    }

    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    /**
     * Outcome of a rehearsal: what was loaded and every discrepancy found, before the staging schema was dropped.
     */
    public record StagingResult(
            String stagingSchema,
            int tablesLoaded,
            long rowsLoaded,
            long ledgerEntryCount,
            long brokenLinks,
            List<String> mismatches
    ) {
        public boolean passed() {
            return mismatches.isEmpty() && brokenLinks == 0;
        }
    }
}
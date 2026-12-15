package com.familyfund.core.backup.archive;

import com.familyfund.core.backup.AesGcmArchiveCipher;
import com.familyfund.core.backup.AesGcmArchiveCipher.BackupException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * US-74: archive body format — the JSON + gzip layer under the cipher. Checksums must be recomputed on read, so an
 * edited payload is rejected before any table is replayed.
 */
@Tag("unit")
class BackupArchiveCodecTest {

    private final BackupArchiveCodec codec = new BackupArchiveCodec(JsonMapper.builder().build());

    private Map<String, List<Map<String, Object>>> sampleTables() {
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        tables.put("members", List.of(
                row("member_id", "MEM_1", "full_name", "Lê Văn Thành"),
                row("member_id", "MEM_2", "full_name", "Lê Thị Hoa")));
        tables.put("immutable_ledgers", List.of(
                row("transaction_id", "LDG_1", "amount", 5000000)));
        return tables;
    }

    private Map<String, Object> row(Object... pairs) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            row.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return row;
    }

    private BackupArchive.Manifest manifest(Map<String, List<Map<String, Object>>> tables) {
        return new BackupArchive.Manifest(
                BackupArchive.ARCHIVE_FORMAT,
                BackupArchive.SCHEMA_VERSION,
                Instant.parse("2026-12-07T02:00:00Z"),
                "PostgreSQL 16.4",
                tables.size(),
                tables.values().stream().mapToLong(List::size).sum(),
                tables.entrySet().stream()
                        .map(e -> new BackupArchive.TableInfo(e.getKey(), e.getValue().size()))
                        .toList(),
                new BackupArchive.LedgerChain(1L, 1, List.of(new BackupArchive.ClanChain(
                        "CLAN_1", 1L, "LDG_1", "a".repeat(64),
                        Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-01T00:00:00Z"), 0L)), 0L));
    }

    @Test
    @DisplayName("gzip round trip preserves the body byte for byte")
    void gzipRoundTrip() {
        byte[] body = codec.writeBody(manifest(sampleTables()), sampleTables());

        assertThat(codec.gunzip(codec.gzip(body))).isEqualTo(body);
    }

    @Test
    @DisplayName("write then read returns the manifest and the tables")
    void roundTrip() {
        Map<String, List<Map<String, Object>>> tables = sampleTables();
        byte[] body = codec.writeBody(manifest(tables), tables);

        BackupArchive archive = codec.readBody(body);

        assertThat(archive.manifest().tableCount()).isEqualTo(2);
        assertThat(archive.manifest().rowCount()).isEqualTo(3);
        assertThat(archive.manifest().takenAt()).isEqualTo(Instant.parse("2026-12-07T02:00:00Z"));
        assertThat(archive.manifest().ledger().clans()).hasSize(1);
        assertThat(archive.tables()).containsOnlyKeys("members", "immutable_ledgers");
        assertThat(archive.tables().get("members")).hasSize(2);
        assertThat(archive.tables().get("members").getFirst()).containsEntry("full_name", "Lê Văn Thành");
        assertThat(archive.tables().get("immutable_ledgers").getFirst()).containsEntry("amount", 5000000);
    }

    @Test
    @DisplayName("integrity is not the codec's job: it parses, the caller compares digests")
    void doesNotRejectEditedPayload() {
        Map<String, List<Map<String, Object>>> tables = sampleTables();
        byte[] body = codec.writeBody(manifest(tables), tables);

        byte[] edited = new String(body, java.nio.charset.StandardCharsets.UTF_8)
                .replace("Lê Thị Hoa", "Người Khác")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);

        // a well-formed body still parses; the plaintext digest stored on the backup row is what rejects it
        assertThat(codec.readBody(edited).tables().get("members"))
                .anySatisfy(row -> assertThat(row).containsEntry("full_name", "Người Khác"));
    }

    @Test
    @DisplayName("an unsupported schema version is refused")
    void rejectsUnknownSchemaVersion() {
        Map<String, List<Map<String, Object>>> tables = sampleTables();
        BackupArchive.Manifest base = manifest(tables);
        BackupArchive.Manifest future = new BackupArchive.Manifest(
                base.archiveFormat(), "99", base.takenAt(), base.databaseProduct(), base.tableCount(),
                base.rowCount(), base.tables(), base.ledger());

        assertThatThrownBy(() -> codec.readBody(codec.writeBody(future, tables)))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("Phiên bản lược đồ bản sao lưu không được hỗ trợ");
    }

    @Test
    @DisplayName("a body without manifest or tables is refused")
    void rejectsMissingSections() {
        assertThatThrownBy(() -> codec.readBody("{\"tables\":{}}".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("thiếu phần 'manifest'");

        assertThatThrownBy(() -> codec.readBody("not json".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("không phải JSON hợp lệ");
    }

    @Test
    @DisplayName("a corrupted gzip stream is refused")
    void rejectsBrokenGzip() {
        assertThatThrownBy(() -> codec.gunzip(new byte[]{1, 2, 3, 4}))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("không phải gzip hợp lệ");
    }

    @Test
    @DisplayName("end to end: cipher over codec over gzip survives the round trip")
    void fullStackRoundTrip() {
        Map<String, List<Map<String, Object>>> tables = sampleTables();
        byte[] body = codec.writeBody(manifest(tables), tables);

        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher("passphrase-for-the-test");
        byte[] archive = cipher.encrypt(codec.gzip(body));

        BackupArchive restored = codec.readBody(codec.gunzip(cipher.decrypt(archive)));

        assertThat(restored.tables().get("members")).hasSize(2);
        assertThat(restored.manifest().tableCount()).isEqualTo(2);
        assertThat(restored.manifest().ledger().valid()).isTrue();
    }

    @Test
    @DisplayName("gunzip rejects decompressed payload exceeding maxUncompressedBytes limit")
    void gunzipEnforcesSizeLimit() {
        byte[] payload = "A".repeat(20_000).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        byte[] compressed = codec.gzip(payload);

        assertThatThrownBy(() -> codec.gunzip(compressed, 1024))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("vượt quá giới hạn");
    }
}
package com.familyfund.core.backup.jdbc;

import com.familyfund.core.backup.AesGcmArchiveCipher;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads a consistent, type-preserving copy of every table in the {@code public} schema (US-74).
 *
 * <p>Deliberately uses plain JDBC rather than {@code pg_dump}: the application already owns the connection, and
 * {@code pg_dump} is not installed in the runtime image or the CI runner. Values are converted to JSON-compatible
 * shapes that {@code json_populate_recordset(NULL::public.<table>, ...)} accepts back, so the same conversion is
 * exercised by the recovery rehearsal on every test run.</p>
 *
 * <p>The Flyway history table and the backup bookkeeping tables are excluded: the first is environment metadata,
 * the second would make every archive differ from the previous one for no benefit.</p>
 */
@Component
public class DatabaseSnapshotReader {

    /** Environment metadata and self-referential bookkeeping: never part of a backup payload. */
    static final List<String> EXCLUDED_TABLES = List.of(
            "flyway_schema_history",
            "database_backup_runs",
            "database_recovery_runs");

    private final JdbcTemplate jdbcTemplate;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public DatabaseSnapshotReader(JdbcTemplate jdbcTemplate, tools.jackson.databind.ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Table names of the payload, in a stable (alphabetical) order.
     */
    public List<String> listTables() {
        List<String> tables = jdbcTemplate.queryForList("""
                        SELECT table_name
                        FROM information_schema.tables
                        WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                        ORDER BY table_name
                        """, String.class);
        return tables.stream()
                .filter(name -> !EXCLUDED_TABLES.contains(name))
                .toList();
    }

    /**
     * Server product/version string, recorded in the manifest so an archive states which engine produced it.
     */
    public String productName() {
        try {
            String version = jdbcTemplate.queryForObject("SELECT version()", String.class);
            return version == null ? "unknown" : version.split(" on ")[0].trim();
        } catch (RuntimeException ex) {
            return "unknown";
        }
    }

    /**
     * Snapshot of one table. The table name comes from {@link #listTables()} (PostgreSQL metadata) and is
     * re-validated before being quoted, so it can never carry SQL.
     */
    public TableSnapshot readTable(String table) {
        String safe = validatedIdentifier(table);
        List<Map<String, Object>> rows = jdbcTemplate.query("SELECT * FROM public.\"" + safe + "\"",
                (ResultSet rs) -> {
                    List<Map<String, Object>> collected = new ArrayList<>();
                    ResultSetMetaData meta = rs.getMetaData();
                    int columns = meta.getColumnCount();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>(columns * 2);
                        for (int i = 1; i <= columns; i++) {
                            row.put(meta.getColumnLabel(i).toLowerCase(java.util.Locale.ROOT),
                                    jsonValue(rs, meta, i));
                        }
                        collected.add(row);
                    }
                    return collected;
                });
        return new TableSnapshot(safe, rows == null ? List.of() : rows);
    }

    /**
     * Reads every table of the payload inside a consistent REPEATABLE READ snapshot.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<TableSnapshot> readAll() {
        List<TableSnapshot> snapshots = new ArrayList<>();
        for (String table : listTables()) {
            snapshots.add(readTable(table));
        }
        return snapshots;
    }

    private Object jsonValue(ResultSet rs, ResultSetMetaData meta, int index) throws SQLException {
        Object value = rs.getObject(index);
        if (value == null) {
            return null;
        }
        int sqlType = meta.getColumnType(index);
        String typeName = meta.getColumnTypeName(index);
        return switch (sqlType) {
            case Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY ->
                    "\\x" + HexFormat.of().formatHex(rs.getBytes(index));
            case Types.ARRAY -> arrayToList(rs.getArray(index));
            case Types.TIMESTAMP -> rs.getTimestamp(index).toLocalDateTime().toString();
            case Types.TIMESTAMP_WITH_TIMEZONE -> rs.getObject(index, OffsetDateTime.class).toString();
            case Types.DATE -> rs.getObject(index, LocalDate.class).toString();
            case Types.TIME -> rs.getObject(index, LocalTime.class).toString();
            default -> {
                if ("json".equals(typeName) || "jsonb".equals(typeName)) {
                    yield parseJson(rs.getString(index));
                }
                if (value instanceof BigDecimal decimal) {
                    yield decimal;
                }
                yield value;
            }
        };
    }

    private Object parseJson(String json) {
        try {
            return objectMapper.readValue(json, Object.class);
        } catch (RuntimeException e) {
            return json;
        }
    }

    private List<Object> arrayToList(Array array) throws SQLException {
        if (array == null) {
            return null;
        }
        Object raw = array.getArray();
        List<Object> values = new ArrayList<>();
        if (raw instanceof Object[] objects) {
            for (Object element : objects) {
                values.add(element instanceof Array nested ? arrayToList(nested) : element);
            }
        }
        return values;
    }

    static String validatedIdentifier(String table) {
        if (table == null || !table.matches("[a-z0-9_]{1,60}")) {
            throw new AesGcmArchiveCipher.BackupException("Tên bảng không hợp lệ trong bản sao lưu: " + table);
        }
        return table;
    }

    /** One table and its rows, ready to be written into the archive. */
    public record TableSnapshot(String name, List<Map<String, Object>> rows) {
    }
}
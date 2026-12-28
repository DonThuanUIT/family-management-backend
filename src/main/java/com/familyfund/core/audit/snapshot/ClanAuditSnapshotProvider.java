package com.familyfund.core.audit.snapshot;

import com.familyfund.core.audit.model.AuditEntityType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Slf4j
@Component
@RequiredArgsConstructor
public class ClanAuditSnapshotProvider implements AuditSnapshotProvider {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public AuditEntityType supports() {
        return AuditEntityType.CLAN;
    }

    @Override
    public Optional<Map<String, Object>> snapshot(String entityId, String clanId) {
        String targetClanId = (entityId != null && !entityId.isBlank()) ? entityId.trim() : clanId;
        if (targetClanId == null || targetClanId.isBlank()) {
            return Optional.empty();
        }
        try {
            String sql = "SELECT clan_id, clan_name, ancestor_name, origin_location, established_year, " +
                    "description, bank_bin, bank_account_number, bank_account_name, qr_template, clan_status " +
                    "FROM clans WHERE clan_id = ?";
            return jdbcTemplate.query(sql, rs -> {
                if (rs.next()) {
                    Map<String, Object> map = new LinkedHashMap<>();
                    map.put("clanId", rs.getString("clan_id"));
                    map.put("clanName", rs.getString("clan_name"));
                    map.put("ancestorName", rs.getString("ancestor_name"));
                    map.put("originLocation", rs.getString("origin_location"));
                    map.put("establishedYear", rs.getObject("established_year"));
                    map.put("description", rs.getString("description"));
                    map.put("bankBin", rs.getString("bank_bin"));
                    map.put("bankAccountNumber", rs.getString("bank_account_number"));
                    map.put("bankAccountName", rs.getString("bank_account_name"));
                    map.put("qrTemplate", rs.getString("qr_template"));
                    map.put("clanStatus", rs.getString("clan_status"));
                    return Optional.of(map);
                }
                return Optional.empty();
            }, targetClanId.trim());
        } catch (Exception ex) {
            log.warn("Failed to capture clan snapshot for clanId={}: {}", targetClanId, ex.getMessage());
            return Optional.empty();
        }
    }
}

package com.familyfund.core.audit.snapshot;

import com.familyfund.core.audit.model.AuditEntityType;
import com.familyfund.core.security.SystemRoles;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Global admin assignments are keyed by account, including accounts without a clan. */
@Component
public record RoleAuditSnapshotProvider(JdbcTemplate jdbc) implements AuditSnapshotProvider {
    @Override
    public AuditEntityType supports() {
        return AuditEntityType.ROLE;
    }

    @Override
    public Optional<Map<String, Object>> snapshot(String entityId, String clanId) {
        Boolean assigned = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM account_roles WHERE account_id = ? AND role_id = ?)
                """, Boolean.class, entityId.trim(), SystemRoles.ADMIN);
        return Optional.of(Map.of(SystemRoles.ADMIN, assigned));
    }
}

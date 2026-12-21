package com.familyfund.admin.internal.service;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Tag("integration")
@Transactional
class SystemAdminIntegrationTest {
    @Autowired SystemAdminService admin;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.familyfund.core.audit.snapshot.RoleAuditSnapshotProvider snapshots;

    @Test
    void grantAndRevokeCaptureOnlyTheRealAdminMembership() {
        String id = "S4_ROLE_AUDIT";
        jdbc.update("""
                INSERT INTO user_accounts(account_id, phone_number, password_hash)
                VALUES (?, '0998886721', 'unused')
                """, id);
        var before = snapshots.snapshot(id, null).orElseThrow();
        admin.grantAdminRole(id);
        var granted = snapshots.snapshot(id, null).orElseThrow();
        admin.revokeAdminRole(id);
        var revoked = snapshots.snapshot(id, null).orElseThrow();
        assertThat(before).isEqualTo(java.util.Map.of("ROLE_ADMIN", false));
        assertThat(granted).isEqualTo(java.util.Map.of("ROLE_ADMIN", true));
        assertThat(revoked).isEqualTo(before);
    }

    @Test
    void dashboardAndFiltersIncludeBothClansAndIndependentAdmin() {
        var before = admin.getDashboardSummary();
        jdbc.update("INSERT INTO clans (clan_id, clan_name) VALUES ('S4_A', 'SprintFour Alpha')");
        jdbc.update("INSERT INTO clans (clan_id, clan_name, clan_status) VALUES ('S4_B', 'SprintFour Beta', 'Suspended')");
        var after = admin.getDashboardSummary();
        assertThat(after.totalClans()).isEqualTo(before.totalClans() + 2);
        assertThat(after.activeClans()).isEqualTo(before.activeClans() + 1);
        assertThat(after.suspendedClans()).isEqualTo(before.suspendedClans() + 1);
        assertThat(admin.listClans("SprintFour", null, 0, 1).totalElements()).isEqualTo(2);
        assertThat(admin.listClans("SprintFour", "Suspended", 0, 10).items())
                .extracting(row -> row.clanId()).containsExactly("S4_B");
        assertThat(after.totalGlobalAdmins()).isPositive();
        assertThat(admin.listAccounts(null, null, "ROLE_ADMIN", "Active", 0, 10).totalElements())
                .isEqualTo(after.totalGlobalAdmins());
    }
}

package com.familyfund.admin.internal.service;

import com.familyfund.admin.internal.dto.AdminAccountSummaryResponse;
import com.familyfund.admin.internal.dto.AdminClanSummaryResponse;
import com.familyfund.admin.internal.dto.UpdateAccountStatusRequest;
import com.familyfund.admin.internal.dto.UpdateClanStatusRequest;
import com.familyfund.core.exception.BadRequestException;
import com.familyfund.core.exception.ResourceNotFoundException;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.identity.api.IdentityRoleCommandService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class SystemAdminServiceImplTest {

    @Mock
    private NamedParameterJdbcTemplate jdbc;
    @Mock
    private IdentityRoleCommandService identityRoleCommandService;
    @Mock
    private CurrentUserProvider currentUserProvider;

    @InjectMocks
    private SystemAdminServiceImpl service;

    private AdminClanSummaryResponse sampleClan(String clanId, String status) {
        return new AdminClanSummaryResponse(
                clanId, "Dòng họ " + clanId, "Tiên tổ", "Hà Nội", 1900,
                status, 12, 2, 5, 3, new BigDecimal("50000000.00"), Instant.now());
    }

    private AdminAccountSummaryResponse sampleAccount(String accountId, String status, List<String> roles) {
        return new AdminAccountSummaryResponse(
                accountId, null, "Admin User", "0900000001", "admin@gtvn.vn",
                null, null, status, roles, roles.contains(SystemRoles.ADMIN), Instant.now());
    }

    @Test
    @DisplayName("updateClanStatus updates status, revokes sessions on suspend, and throws 404 when missing")
    @SuppressWarnings("unchecked")
    void updateClanStatus() {
        when(jdbc.update(contains("UPDATE clans"), any(MapSqlParameterSource.class))).thenReturn(1);
        when(jdbc.update(contains("UPDATE user_accounts"), any(MapSqlParameterSource.class))).thenReturn(2);
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleClan("CLAN_A", "Suspended")));

        var res = service.updateClanStatus("CLAN_A", new UpdateClanStatusRequest("Suspended"));
        assertThat(res.clanStatus()).isEqualTo("Suspended");
        verify(jdbc).update(contains("UPDATE user_accounts"), any(MapSqlParameterSource.class));

        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleClan("CLAN_A", "Active")));
        var activeRes = service.updateClanStatus("CLAN_A", new UpdateClanStatusRequest("Active"));
        assertThat(activeRes.clanStatus()).isEqualTo("Active");
        verify(jdbc, org.mockito.Mockito.times(1))
                .update(contains("UPDATE user_accounts"), any(MapSqlParameterSource.class));

        when(jdbc.update(contains("UPDATE clans"), any(MapSqlParameterSource.class))).thenReturn(0);
        assertThatThrownBy(() -> service.updateClanStatus("CLAN_MISSING", new UpdateClanStatusRequest("Active")))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("updateAccountStatus blocks self-lockout and last active admin lockout")
    @SuppressWarnings("unchecked")
    void updateAccountStatusGuards() {
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_SELF"));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_SELF", "Active", List.of(SystemRoles.ADMIN))));

        assertThatThrownBy(() -> service.updateAccountStatus("ACC_SELF", new UpdateAccountStatusRequest("Suspended")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("tự khóa");

        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_OTHER", "Active", List.of(SystemRoles.ADMIN))));
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Long.class))).thenReturn(0L);

        assertThatThrownBy(() -> service.updateAccountStatus("ACC_OTHER", new UpdateAccountStatusRequest("Deactivated")))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("cuối cùng");
    }

    @Test
    @DisplayName("grantAdminRole requires Active account and delegates to IdentityRoleCommandService")
    @SuppressWarnings("unchecked")
    void grantAdminRole() {
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_INACTIVE", "Suspended", List.of(SystemRoles.MEMBER))));
        assertThatThrownBy(() -> service.grantAdminRole("ACC_INACTIVE"))
                .isInstanceOf(BadRequestException.class);

        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_OK", "Active", List.of(SystemRoles.MEMBER))))
                .thenReturn(List.of(sampleAccount("ACC_OK", "Active", List.of(SystemRoles.ADMIN, SystemRoles.MEMBER))));

        var granted = service.grantAdminRole("ACC_OK");
        assertThat(granted.roles()).contains(SystemRoles.ADMIN);
        verify(identityRoleCommandService).assignRoleToAccount("ACC_OK", SystemRoles.ADMIN);
    }

    @Test
    @DisplayName("revokeAdminRole blocks self-revoke and delegates valid revoke")
    @SuppressWarnings("unchecked")
    void revokeAdminRole() {
        when(currentUserProvider.currentAccountId()).thenReturn(Optional.of("ACC_SELF"));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_SELF", "Active", List.of(SystemRoles.ADMIN))));

        assertThatThrownBy(() -> service.revokeAdminRole("ACC_SELF"))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("tự thu hồi");

        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleAccount("ACC_2", "Active", List.of(SystemRoles.ADMIN))))
                .thenReturn(List.of(sampleAccount("ACC_2", "Active", List.of(SystemRoles.MEMBER))));
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Long.class))).thenReturn(1L);

        var revoked = service.revokeAdminRole("ACC_2");
        assertThat(revoked.roles()).doesNotContain(SystemRoles.ADMIN);
        verify(identityRoleCommandService).revokeRoleFromAccount("ACC_2", SystemRoles.ADMIN);
    }

    @Test
    @DisplayName("getDashboardSummary returns aggregated cross-clan metrics")
    @SuppressWarnings("unchecked")
    void getDashboardSummary() {
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(Long.class)))
                .thenReturn(3L, 2L, 1L, 10L, 8L, 1L, 45L, 7L, 120L);
        when(jdbc.queryForObject(anyString(), any(MapSqlParameterSource.class), eq(BigDecimal.class)))
                .thenReturn(new BigDecimal("150000000.00"));
        when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
                .thenReturn(List.of(sampleClan("CLAN_1", "Active")));

        var summary = service.getDashboardSummary();
        assertThat(summary.totalClans()).isEqualTo(3L);
        assertThat(summary.totalCommonFundBalance()).isEqualByComparingTo("150000000.00");
        assertThat(summary.recentClans()).hasSize(1);
    }
}

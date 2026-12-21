package com.familyfund.core.audit.service;

import com.familyfund.core.audit.entity.AuditLog;
import com.familyfund.core.audit.repository.SystemAuditLogRepository;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.core.security.JwtPrincipal;
import com.familyfund.core.security.SystemRoles;
import com.familyfund.core.tenant.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class AuditQueryServiceImplTest {

    @Mock
    private SystemAuditLogRepository auditLogRepository;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private NamedParameterJdbcTemplate jdbc;

    @InjectMocks
    private AuditQueryServiceImpl service;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    private AuditLog sample(String id, String clanId) {
        return AuditLog.builder()
                .auditId(id)
                .clanId(clanId)
                .actorAccountId("ACC_1")
                .actionType("STATUS_CHANGE")
                .entityType("CLAN")
                .entityId(clanId)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    @DisplayName("S4-06: Global ROLE_ADMIN reads audit log detail across clans via findById when no clan filter is set")
    void globalAdminReadsDetailAcrossClans() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(currentUserProvider.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("ACC_ADMIN", null, null)));
        when(auditLogRepository.findById("AUD_OTHER")).thenReturn(Optional.of(sample("AUD_OTHER", "CLAN_B")));

        var result = service.getAuditLogDetail("AUD_OTHER");

        assertThat(result.auditId()).isEqualTo("AUD_OTHER");
        assertThat(result.clanId()).isEqualTo("CLAN_B");
        verify(auditLogRepository).findById("AUD_OTHER");
    }

    @Test
    @DisplayName("S4-06: ROLE_CLAN_HEAD remains strictly scoped to active clan")
    void clanHeadRemainsScopedToClan() {
        TenantContext.setClanId("CLAN_A");
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(true);
        when(auditLogRepository.findByAuditIdAndClanId("AUD_A", "CLAN_A"))
                .thenReturn(Optional.of(sample("AUD_A", "CLAN_A")));

        var result = service.getAuditLogDetail("AUD_A");

        assertThat(result.clanId()).isEqualTo("CLAN_A");
        verify(auditLogRepository).findByAuditIdAndClanId("AUD_A", "CLAN_A");
    }

    @Test
    @DisplayName("S4-06: Global ROLE_ADMIN lists audit logs across all clans or filtered by filterClanId")
    @SuppressWarnings("unchecked")
    void globalAdminListsLogs() {
        when(currentUserProvider.hasAuthority(SystemRoles.CLAN_HEAD)).thenReturn(false);
        when(currentUserProvider.hasAuthority(SystemRoles.ADMIN)).thenReturn(true);
        when(currentUserProvider.currentJwtPrincipal()).thenReturn(Optional.of(new JwtPrincipal("ACC_ADMIN", null, null)));
        when(auditLogRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(sample("AUD_1", "CLAN_A"), sample("AUD_2", "CLAN_B"))));

        var page = service.getAuditLogs(0, 20, null, null, null, null, null, null, null);
        assertThat(page.totalElements()).isEqualTo(2L);
        assertThat(page.items()).hasSize(2);
    }
}

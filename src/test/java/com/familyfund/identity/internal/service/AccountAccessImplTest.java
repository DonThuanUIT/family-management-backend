package com.familyfund.identity.internal.service;
import com.familyfund.core.security.CurrentUserProvider;
import com.familyfund.genealogy.api.GenealogyQueryService;
import com.familyfund.genealogy.api.dto.MemberSummaryDto;
import com.familyfund.identity.api.IdentityRoleCommandService;
import com.familyfund.identity.internal.entity.*;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.security.access.AccessDeniedException;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
@Tag("unit")
class AccountAccessImplTest {
    CurrentUserProvider user = mock(CurrentUserProvider.class);
    UserAccountRepository accounts = mock(UserAccountRepository.class);
    GenealogyQueryService genealogy = mock(GenealogyQueryService.class);
    IdentityRoleCommandService roleCommands = mock(IdentityRoleCommandService.class);
    AccountAccessImpl service = new AccountAccessImpl(user, accounts, genealogy, roleCommands);
    UserAccount account;
    @BeforeEach void init() {
        account = UserAccount.builder().accountId("ACCOUNT").memberId("MEMBER").accountStatus(AccountStatus.Active)
            .roles(new HashSet<>(Set.of(SystemRole.builder().roleId("ROLE_MEMBER").roleName("Synthetic role").build()))).build();
        when(user.currentAccountId()).thenReturn(Optional.of("ACCOUNT"));
        when(accounts.findById("ACCOUNT")).thenReturn(Optional.of(account));
    }
    @Test void readsLiveBindingsAndRolesAgainEveryTime() {
        when(genealogy.findMemberSummary("MEMBER")).thenReturn(Optional.of(new MemberSummaryDto("MEMBER","Synthetic","CLAN_A","BRANCH_A")));
        assertThat(service.current().clanId()).isEqualTo("CLAN_A");
        account.getRoles().clear();
        assertThat(service.current().roles()).isEmpty();
        verify(accounts,times(2)).findById("ACCOUNT");
    }
    @ParameterizedTest @EnumSource(value=AccountStatus.class,names={"PendingApproval","Suspended","Deactivated"})
    void inactiveAccountDenied(AccountStatus status) {
        account.setAccountStatus(status);
        assertThatThrownBy(service::current).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(genealogy);
    }
    @Test void unlinkedAccountDenied() {
        account.setMemberId(null);
        assertThatThrownBy(service::current).isInstanceOf(AccessDeniedException.class);
    }
    @Test void missingAccountDenied() {
        when(accounts.findById("ACCOUNT")).thenReturn(Optional.empty());
        assertThatThrownBy(service::current).isInstanceOf(AccessDeniedException.class);
    }
    @Test void missingMemberDenied() {
        when(genealogy.findMemberSummary("MEMBER")).thenReturn(Optional.empty());
        assertThatThrownBy(service::current).isInstanceOf(AccessDeniedException.class);
    }
    @Test void repositoryFailurePropagatesForGuardToSanitize() {
        when(accounts.findById("ACCOUNT")).thenThrow(new IllegalStateException("synthetic failure"));
        assertThatThrownBy(service::current).isInstanceOf(IllegalStateException.class);
    }

    @Test void currentAccountAllowsActiveUnlinkedGlobalAdminOnly() {
        UserAccount globalAdmin = UserAccount.builder()
                .accountId("ACC_GLOBAL_ADMIN")
                .memberId(null)
                .accountStatus(AccountStatus.Active)
                .roles(new HashSet<>(Set.of(SystemRole.builder().roleId("ROLE_ADMIN").roleName("Admin").build())))
                .build();
        when(user.currentAccountId()).thenReturn(Optional.of("ACC_GLOBAL_ADMIN"));
        when(accounts.findById("ACC_GLOBAL_ADMIN")).thenReturn(Optional.of(globalAdmin));

        var snapshot = service.currentAccount();
        assertThat(snapshot.accountId()).isEqualTo("ACC_GLOBAL_ADMIN");
        assertThat(snapshot.memberId()).isNull();
        assertThat(snapshot.clanId()).isNull();
        assertThat(snapshot.hasRole("ROLE_ADMIN")).isTrue();

        // Inactive global admin denied
        globalAdmin.setAccountStatus(AccountStatus.Suspended);
        assertThatThrownBy(service::currentAccount).isInstanceOf(AccessDeniedException.class);

        // Unlinked non-admin denied
        globalAdmin.setAccountStatus(AccountStatus.Active);
        globalAdmin.setRoles(new HashSet<>(Set.of(SystemRole.builder().roleId("ROLE_MEMBER").roleName("Member").build())));
        assertThatThrownBy(service::currentAccount).isInstanceOf(AccessDeniedException.class);
    }
}

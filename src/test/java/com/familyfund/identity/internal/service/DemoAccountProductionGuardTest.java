package com.familyfund.identity.internal.service;

import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.DefaultApplicationArguments;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@Tag("unit")
class DemoAccountProductionGuardTest {

    @Mock
    private UserAccountRepository userAccountRepository;

    @InjectMocks
    private DemoAccountProductionGuard guard;

    @Test
    @DisplayName("Deactivates untouched V6 demo accounts and increments sessionVersion while leaving rotated passwords active")
    @SuppressWarnings("unchecked")
    void run_deactivatesOnlyUntouchedDemoAccounts() {
        UserAccount demoUntouched = UserAccount.builder()
                .accountId("ACC_TRUONG_TOC")
                .phoneNumber("0901234567")
                .passwordHash(DemoAccountProductionGuard.V6_DEMO_BCRYPT_HASH)
                .accountStatus(AccountStatus.Active)
                .sessionVersion(2L)
                .build();

        UserAccount demoAlreadyRotated = UserAccount.builder()
                .accountId("ACC_TRUONG_CHI")
                .phoneNumber("0902345678")
                .passwordHash("$2a$10$CustomRotatedPasswordHashDifferentFromV6")
                .accountStatus(AccountStatus.Active)
                .sessionVersion(1L)
                .build();

        UserAccount demoAlreadyDeactivated = UserAccount.builder()
                .accountId("ACC_MAI_ANH")
                .phoneNumber("0903888999")
                .passwordHash(DemoAccountProductionGuard.V6_DEMO_BCRYPT_HASH)
                .accountStatus(AccountStatus.Deactivated)
                .sessionVersion(3L)
                .build();

        when(userAccountRepository.findAllById(DemoAccountProductionGuard.DEMO_ACCOUNT_IDS))
                .thenReturn(List.of(demoUntouched, demoAlreadyRotated, demoAlreadyDeactivated));

        guard.run(new DefaultApplicationArguments());

        ArgumentCaptor<List<UserAccount>> captor = ArgumentCaptor.forClass(List.class);
        verify(userAccountRepository).saveAll(captor.capture());

        List<UserAccount> saved = captor.getValue();
        assertThat(saved).containsExactly(demoUntouched);
        assertThat(demoUntouched.getAccountStatus()).isEqualTo(AccountStatus.Deactivated);
        assertThat(demoUntouched.getSessionVersion()).isEqualTo(3L);
        assertThat(demoAlreadyRotated.getAccountStatus()).isEqualTo(AccountStatus.Active);
        assertThat(demoAlreadyRotated.getSessionVersion()).isEqualTo(1L);
    }

    @Test
    @DisplayName("Does not write when no V6 demo accounts need deactivation")
    void run_noMatches_skipsSave() {
        when(userAccountRepository.findAllById(DemoAccountProductionGuard.DEMO_ACCOUNT_IDS))
                .thenReturn(List.of());

        guard.run(new DefaultApplicationArguments());

        verify(userAccountRepository, never()).saveAll(anyList());
    }

    @Test
    @DisplayName("S4-06: ACC_GLOBAL_ADMIN demo account is included in production guard deactivation list")
    void demoAccountListIncludesGlobalAdmin() {
        assertThat(DemoAccountProductionGuard.DEMO_ACCOUNT_IDS).contains("ACC_GLOBAL_ADMIN");
    }
}

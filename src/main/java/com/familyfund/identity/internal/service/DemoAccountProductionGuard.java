package com.familyfund.identity.internal.service;

import com.familyfund.identity.internal.entity.AccountStatus;
import com.familyfund.identity.internal.entity.UserAccount;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * Production safeguard that deactivates any V6 demo seed accounts still carrying
 * the public default password hash ('123456') and revokes their active sessions.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.security.disable-demo-accounts", havingValue = "true")
public class DemoAccountProductionGuard implements ApplicationRunner {

    static final List<String> DEMO_ACCOUNT_IDS = List.of(
            "ACC_TRUONG_TOC", "ACC_TRUONG_CHI", "ACC_MAI_ANH", "ACC_GLOBAL_ADMIN");
    static final String V6_DEMO_BCRYPT_HASH = "$2a$10$Qm3GcpGYz4Vhu.P48QULFOL0Wx5PUi8hiz0eXipEDiM6ROYVDRpzm";

    private final UserAccountRepository userAccountRepository;

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        List<UserAccount> accounts = userAccountRepository.findAllById(DEMO_ACCOUNT_IDS);
        List<UserAccount> toDeactivate = new ArrayList<>();

        for (UserAccount account : accounts) {
            if (V6_DEMO_BCRYPT_HASH.equals(account.getPasswordHash())
                    && account.getAccountStatus() != AccountStatus.Deactivated) {
                account.setAccountStatus(AccountStatus.Deactivated);
                account.setSessionVersion(account.getSessionVersion() + 1);
                toDeactivate.add(account);
            }
        }

        if (!toDeactivate.isEmpty()) {
            userAccountRepository.saveAll(toDeactivate);
            log.warn("SECURITY GUARD: Deactivated {} V6 demo seed accounts with default password in production profile: {}",
                    toDeactivate.size(),
                    toDeactivate.stream().map(UserAccount::getAccountId).toList());
        }
    }
}

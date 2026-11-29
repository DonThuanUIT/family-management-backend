package com.familyfund.identity.internal.service;

import com.familyfund.core.security.SessionVersionVerifier;
import com.familyfund.identity.internal.repository.UserAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AccountSessionVersionVerifier implements SessionVersionVerifier {
    private final UserAccountRepository accounts;

    @Override
    public boolean matches(String accountId, long tokenVersion) {
        return accounts.findSessionVersion(accountId)
                .filter(version -> version == tokenVersion)
                .isPresent();
    }
}

package com.familyfund.genealogy.internal.service;

import com.familyfund.core.security.ClanStatusVerifier;
import com.familyfund.genealogy.internal.repository.ClanRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Genealogy-backed implementation of {@link ClanStatusVerifier}.
 */
@Component
@RequiredArgsConstructor
public class GenealogyClanStatusVerifier implements ClanStatusVerifier {

    private final ClanRepository clanRepository;

    @Override
    public boolean isSuspended(String clanId) {
        if (clanId == null || clanId.isBlank()) {
            return false;
        }
        return clanRepository.findById(clanId.trim())
                .map(clan -> "Suspended".equalsIgnoreCase(clan.getClanStatus()))
                .orElse(false);
    }
}

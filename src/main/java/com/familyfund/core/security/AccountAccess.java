package com.familyfund.core.security;

import java.util.Set;

/** Live identity port: implementation stays in identity, avoiding a genealogy -> identity cycle. */
public interface AccountAccess {
    Snapshot current();

    /**
     * Live identity lookup that also allows standalone Global System Admins ({@code ROLE_ADMIN}
     * with {@code memberId = null} and {@code clanId = null}) for system/admin operations (S4-06).
     */
    default Snapshot currentAccount() {
        return current();
    }

    /** Contacts for already tenant-scoped member IDs; no account means no entry. */
    default java.util.Map<String, Contact> memberContacts(String clanId, java.util.Collection<String> memberIds) {
        return java.util.Map.of();
    }
    /** Called after the member manager's action-specific tenant/branch authorization. */
    default boolean updateMemberContact(String clanId, String memberId, String phone, String email) {
        throw new UnsupportedOperationException("Member contact writes are not available");
    }

    /** Returns true when the member has an active linked user account. */
    default boolean hasActiveAccount(String clanId, String memberId) {
        return true;
    }

    /**
     * Atomically transfers a leadership system role (e.g. ROLE_CLAN_HEAD or ROLE_BRANCH_HEAD)
     * from {@code previousMemberId} (if non-null) to {@code newMemberId} (if non-null).
     */
    default void syncLeadershipRole(String clanId, String previousMemberId, String newMemberId, String roleId) {
        // Default no-op for unit tests that do not wire the identity module.
    }

    record Contact(String phoneNumber, String email) {
        @Override public String toString() { return "Contact[redacted]"; }
    }

    record Snapshot(String accountId, String memberId, String clanId, Set<String> roles) {
        public Snapshot { roles = Set.copyOf(roles); }
        public boolean hasRole(String role) { return roles.contains(role); }
    }
}

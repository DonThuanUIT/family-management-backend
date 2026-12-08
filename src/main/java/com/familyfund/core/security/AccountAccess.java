package com.familyfund.core.security;

import java.util.Set;

/** Live identity port: implementation stays in identity, avoiding a genealogy -> identity cycle. */
public interface AccountAccess {
    Snapshot current();

    /** Contacts for already tenant-scoped member IDs; no account means no entry. */
    default java.util.Map<String, Contact> memberContacts(String clanId, java.util.Collection<String> memberIds) {
        return java.util.Map.of();
    }
    /** Called after the member manager's action-specific tenant/branch authorization. */
    default boolean updateMemberContact(String clanId, String memberId, String phone, String email) {
        throw new UnsupportedOperationException("Member contact writes are not available");
    }
    record Contact(String phoneNumber, String email) {
        @Override public String toString() { return "Contact[redacted]"; }
    }

    record Snapshot(String accountId, String memberId, String clanId, Set<String> roles) {
        public Snapshot { roles = Set.copyOf(roles); }
        public boolean hasRole(String role) { return roles.contains(role); }
    }
}

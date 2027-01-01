package com.familyfund.core.security;

/**
 * Verifies whether a clan tenant is currently suspended so authentication filters
 * can block requests across modules without violating Spring Modulith boundaries.
 */
public interface ClanStatusVerifier {
    boolean isSuspended(String clanId);
}

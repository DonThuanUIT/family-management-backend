package com.familyfund.core.security;

public interface SessionVersionVerifier {
    boolean matches(String accountId, long tokenVersion);
}

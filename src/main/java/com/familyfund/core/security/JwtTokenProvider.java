package com.familyfund.core.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Service component responsible for generating, parsing, and validating JWT Tokens (US-10).
 */
@Slf4j
@Component
public class JwtTokenProvider {

    private static final String FORBIDDEN_DEFAULT_SECRET =
            "404E635266556A586E3272357538782F413F4428472B4B6250645367566B5970";

    private final SecretKey signingKey;
    private final long accessTokenExpirationMs;
    private final long refreshTokenExpirationMs;

    public JwtTokenProvider(
            @Value("${app.jwt.secret:}") String secretKeyPlain,
            @Value("${app.jwt.access-token-expiration-ms:3600000}") long accessTokenExpirationMs,
            @Value("${app.jwt.refresh-token-expiration-ms:604800000}") long refreshTokenExpirationMs
    ) {
        if (secretKeyPlain == null || secretKeyPlain.isBlank()) {
            throw new IllegalStateException("app.jwt.secret (JWT_SECRET) must be configured and non-blank");
        }
        String trimmed = secretKeyPlain.trim();
        if (FORBIDDEN_DEFAULT_SECRET.equalsIgnoreCase(trimmed)) {
            throw new IllegalStateException("app.jwt.secret must not use the well-known default tutorial secret");
        }
        this.signingKey = resolveAndValidateSigningKey(trimmed);
        this.accessTokenExpirationMs = accessTokenExpirationMs;
        this.refreshTokenExpirationMs = refreshTokenExpirationMs;
    }

    private static SecretKey resolveAndValidateSigningKey(String secret) {
        try {
            byte[] decoded = Decoders.BASE64.decode(secret);
            if (decoded.length >= 32) {
                return Keys.hmacShaKeyFor(decoded);
            }
        } catch (Exception ignored) {
            // Fall back to UTF-8 raw bytes if not Base64-encoded
        }
        byte[] rawBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (rawBytes.length < 32) {
            throw new IllegalStateException("app.jwt.secret must be at least 32 bytes (256 bits)");
        }
        return Keys.hmacShaKeyFor(rawBytes);
    }

    private SecretKey getSigningKey() {
        return signingKey;
    }

    /**
     * Generates a signed Access Token embedding identity, clan tenancy, and authorization roles.
     */
    public String generateAccessToken(
            String accountId,
            String clanId,
            String memberId,
            String fullName,
            Set<String> roles
    ) {
        return generateAccessToken(accountId, clanId, memberId, fullName, roles, 0);
    }

    public String generateAccessToken(String accountId, String clanId, String memberId,
                                      String fullName, Set<String> roles, long sessionVersion) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + accessTokenExpirationMs);

        return Jwts.builder()
                .subject(accountId)
                .claim("clanId", clanId)
                .claim("memberId", memberId)
                .claim("fullName", fullName)
                .claim("roles", roles != null ? roles : Collections.emptySet())
                .claim("sessionVersion", sessionVersion)
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey(), Jwts.SIG.HS256)
                .compact();
    }

    /**
     * Generates a signed Refresh Token with a longer validity period.
     */
    public String generateRefreshToken(String accountId) {
        return generateRefreshToken(accountId, 0);
    }

    public String generateRefreshToken(String accountId, long sessionVersion) {
        Date now = new Date();
        Date expiryDate = new Date(now.getTime() + refreshTokenExpirationMs);

        return Jwts.builder()
                .subject(accountId)
                .claim("tokenType", "REFRESH")
                .claim("sessionVersion", sessionVersion)
                .issuedAt(now)
                .expiration(expiryDate)
                .signWith(getSigningKey(), Jwts.SIG.HS256)
                .compact();
    }

    /**
     * Validates signature, structure, and expiration of the provided JWT string.
     */
    public boolean validateToken(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token.trim());
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("Invalid JWT token: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Parses and returns the payload claims from the token.
     */
    public Claims getClaims(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token.trim())
                .getPayload();
    }

    public String getAccountId(String token) {
        return getClaims(token).getSubject();
    }

    public boolean isRefreshToken(String token) {
        return "REFRESH".equals(getClaims(token).get("tokenType", String.class));
    }

    public long getSessionVersion(String token) {
        Object version = getClaims(token).get("sessionVersion");
        return version instanceof Number number ? number.longValue() : 0;
    }

    public String getClanId(String token) {
        return getClaims(token).get("clanId", String.class);
    }

    public String getMemberId(String token) {
        return getClaims(token).get("memberId", String.class);
    }

    public String getFullName(String token) {
        return getClaims(token).get("fullName", String.class);
    }

    @SuppressWarnings("unchecked")
    public Set<String> getRoles(String token) {
        Object rawRoles = getClaims(token).get("roles");
        if (rawRoles instanceof Collection<?> collection) {
            Set<String> roles = new HashSet<>();
            for (Object obj : collection) {
                if (obj != null) {
                    roles.add(obj.toString());
                }
            }
            return roles;
        }
        return Collections.emptySet();
    }

    public long getAccessTokenExpirationSeconds() {
        return accessTokenExpirationMs / 1000;
    }
}

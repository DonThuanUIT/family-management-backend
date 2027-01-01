package com.familyfund.core.security;

import com.familyfund.core.tenant.TenantContext;
import com.familyfund.core.tenant.TenantFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Middleware filter intercepting HTTP requests to decode JWT, inject Principal & Roles,
 * and automatically associate Clan Tenancy context (Task #9 & Task #10).
 */
@Slf4j
@Component
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String AUTHORIZATION_HEADER = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final SessionVersionVerifier sessionVersionVerifier;
    private final ClanStatusVerifier clanStatusVerifier;

    @Autowired
    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            SessionVersionVerifier sessionVersionVerifier,
            ObjectProvider<ClanStatusVerifier> clanStatusVerifierProvider
    ) {
        this(
                jwtTokenProvider,
                sessionVersionVerifier,
                clanStatusVerifierProvider != null ? clanStatusVerifierProvider.getIfAvailable() : null
        );
    }

    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            SessionVersionVerifier sessionVersionVerifier,
            ClanStatusVerifier clanStatusVerifier
    ) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.sessionVersionVerifier = sessionVersionVerifier;
        this.clanStatusVerifier = clanStatusVerifier;
    }

    public JwtAuthenticationFilter(
            JwtTokenProvider jwtTokenProvider,
            SessionVersionVerifier sessionVersionVerifier
    ) {
        this(jwtTokenProvider, sessionVersionVerifier, (ClanStatusVerifier) null);
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        try {
            String jwt = resolveToken(request);

            if (StringUtils.hasText(jwt) && jwtTokenProvider.validateToken(jwt)
                    && !jwtTokenProvider.isRefreshToken(jwt)
                    && sessionVersionVerifier.matches(jwtTokenProvider.getAccountId(jwt),
                            jwtTokenProvider.getSessionVersion(jwt))) {
                String accountId = jwtTokenProvider.getAccountId(jwt);
                String memberId = jwtTokenProvider.getMemberId(jwt);
                Set<String> roles = jwtTokenProvider.getRoles(jwt);

                List<SimpleGrantedAuthority> authorities = roles.stream()
                        .map(SimpleGrantedAuthority::new)
                        .collect(Collectors.toList());

                // JwtPrincipal keeps accountId as the authentication name and exposes the linked
                // members.member_id through MemberLinkedPrincipal for branch-scope authorization.
                UsernamePasswordAuthenticationToken authentication =
                        new UsernamePasswordAuthenticationToken(
                                new JwtPrincipal(accountId, memberId), null, authorities);
                authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

                SecurityContextHolder.getContext().setAuthentication(authentication);

                // Task #9: Automatically synchronize active clan tenancy from JWT claims
                String clanId = jwtTokenProvider.getClanId(jwt);
                if (!roles.contains(SystemRoles.ADMIN)
                        && StringUtils.hasText(clanId)
                        && clanStatusVerifier != null
                        && clanStatusVerifier.isSuspended(clanId)) {
                    log.warn("Blocked request from suspended clan [{}] for account [{}]", clanId, accountId);
                    SecurityContextHolder.clearContext();
                    TenantContext.clear();
                    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write(
                            "{\"success\":false,\"code\":\"CLAN_SUSPENDED\",\"message\":\"Dòng họ hiện đang bị tạm ngưng hoạt động. Vui lòng liên hệ quản trị viên hệ thống.\",\"data\":null}");
                    return;
                }
                // Keep baseline authentication/exception ordering. Only a successfully read clan
                // claim upgrades the immutable principal with trusted tenant information.
                UsernamePasswordAuthenticationToken scopedAuthentication =
                        new UsernamePasswordAuthenticationToken(
                                new JwtPrincipal(accountId, memberId, clanId), null, authorities);
                scopedAuthentication.setDetails(authentication.getDetails());
                SecurityContextHolder.getContext().setAuthentication(scopedAuthentication);

                if (StringUtils.hasText(clanId)) {
                    String requestedTenant = TenantContext.getClanId();
                    if (requestedTenant == null || TenantContext.DEFAULT_CLAN_ID.equals(requestedTenant)) {
                        TenantContext.setClanId(clanId);
                    } else if (!clanId.equals(requestedTenant)) {
                        log.warn("Tenant mismatch blocked for account [{}]: JWT clan [{}] != requested tenant [{}]",
                                accountId, clanId, requestedTenant);
                        SecurityContextHolder.clearContext();
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        response.setContentType("application/json;charset=UTF-8");
                        response.getWriter().write(
                                "{\"success\":false,\"message\":\"Không được phép truy cập dữ liệu của dòng họ khác (Tenant mismatch)\",\"data\":null}");
                        return;
                    }
                } else if (roles.contains(SystemRoles.ADMIN) && !StringUtils.hasText(memberId)) {
                    String explicitClan = resolveValidatedAdminTargetClan(request);
                    if ("INVALID".equals(explicitClan)) {
                        log.warn("Invalid or conflicting X-Clan-Id rejected for global admin [{}]", accountId);
                        SecurityContextHolder.clearContext();
                        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                        response.setContentType("application/json;charset=UTF-8");
                        response.getWriter().write(
                                "{\"success\":false,\"message\":\"Mã dòng họ (X-Clan-Id) không hợp lệ hoặc xung đột\",\"data\":null}");
                        return;
                    }
                    if (explicitClan != null) {
                        TenantContext.setClanId(explicitClan);
                    }
                }

                log.debug("Authenticated account [{}] with roles {} and clan [{}]",
                        accountId, roles, clanId);
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context: {}", ex.getMessage());
        }

        filterChain.doFilter(request, response);
    }

    private String resolveValidatedAdminTargetClan(HttpServletRequest request) {
        String resolved = null;
        for (String header : Collections.list(request.getHeaders(TenantFilter.HEADER_CLAN_ID))) {
            if (!StringUtils.hasText(header)) continue;
            String candidate = header.trim();
            if (!candidate.matches("[A-Za-z0-9_-]{1,20}")) return "INVALID";
            if (resolved == null) {
                resolved = candidate;
            } else if (!resolved.equals(candidate)) {
                return "INVALID";
            }
        }
        String[] params = request.getParameterValues(TenantFilter.PARAM_CLAN_ID);
        if (params != null) {
            for (String param : params) {
                if (!StringUtils.hasText(param)) continue;
                String candidate = param.trim();
                if (!candidate.matches("[A-Za-z0-9_-]{1,20}")) return "INVALID";
                if (resolved == null) {
                    resolved = candidate;
                } else if (!resolved.equals(candidate)) {
                    return "INVALID";
                }
            }
        }
        return resolved;
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader(AUTHORIZATION_HEADER);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(BEARER_PREFIX)) {
            return bearerToken.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }
}

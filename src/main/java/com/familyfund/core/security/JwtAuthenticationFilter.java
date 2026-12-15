package com.familyfund.core.security;

import com.familyfund.core.tenant.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Middleware filter intercepting HTTP requests to decode JWT, inject Principal & Roles,
 * and automatically associate Clan Tenancy context (Task #9 & Task #10).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthenticationFilter extends OncePerRequestFilter {

    public static final String AUTHORIZATION_HEADER = "Authorization";
    public static final String BEARER_PREFIX = "Bearer ";

    private final JwtTokenProvider jwtTokenProvider;
    private final SessionVersionVerifier sessionVersionVerifier;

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
                }

                log.debug("Authenticated account [{}] with roles {} and clan [{}]",
                        accountId, roles, clanId);
            }
        } catch (Exception ex) {
            log.error("Could not set user authentication in security context: {}", ex.getMessage());
        }

        filterChain.doFilter(request, response);
    }

    private String resolveToken(HttpServletRequest request) {
        String bearerToken = request.getHeader(AUTHORIZATION_HEADER);
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith(BEARER_PREFIX)) {
            return bearerToken.substring(BEARER_PREFIX.length()).trim();
        }
        return null;
    }
}

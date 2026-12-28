package com.familyfund.core.tenant;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Filter that intercepts incoming HTTP requests to resolve the active tenant (Clan ID).
 * Priority: Query parameter (?clanId=...) > Header (X-Clan-Id) > Default (CLAN_DEFAULT).
 *
 * <p>Runs after Spring Boot's {@code OrderedCharacterEncodingFilter}
 * ({@code Ordered.HIGHEST_PRECEDENCE}) so Tomcat does not parse {@code multipart/form-data}
 * text parts as {@code ISO-8859-1} when {@code getParameter} is invoked, while still
 * running before Spring Security.</p>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class TenantFilter extends OncePerRequestFilter {

    public static final String HEADER_CLAN_ID = "X-Clan-Id";
    public static final String PARAM_CLAN_ID = "clanId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        try {
            if (request.getCharacterEncoding() == null) {
                request.setCharacterEncoding(StandardCharsets.UTF_8.name());
            }
            String clanId = request.getParameter(PARAM_CLAN_ID);
            if (clanId == null || clanId.isBlank()) {
                clanId = request.getHeader(HEADER_CLAN_ID);
            }

            TenantContext.setClanId(clanId);
            filterChain.doFilter(request, response);
        } finally {
            TenantContext.clear();
        }
    }
}

package com.familyfund.core.config;

import com.familyfund.core.security.JwtAuthenticationEntryPoint;
import com.familyfund.core.security.JwtAuthenticationFilter;
import com.familyfund.core.security.LedgerImmutabilityHttpFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;

    @Value("${app.cors.allowed-origins:http://localhost:3000,http://localhost:8080,http://127.0.0.1:3000,http://127.0.0.1:8080}")
    private String allowedOriginsRaw = "http://localhost:3000,http://localhost:8080,http://127.0.0.1:3000,http://127.0.0.1:8080";

    @Value("${app.swagger.enabled:true}")
    private boolean swaggerEnabled = true;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(jwtAuthenticationEntryPoint))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/v1/health").permitAll()
                        // Public: Auth endpoints (registration, OTP, login, refresh token)
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-creator").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-otp/send").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-otp/verify").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-creator/send-otp").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/refresh-token").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/password-recovery/reset").permitAll()
                        // Public: Previewing invitation, viewing onboarding tree, and submitting join request (US-17)
                        .requestMatchers(HttpMethod.GET, "/api/v1/invitations/manage").hasAnyRole("CLAN_HEAD", "BRANCH_HEAD", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/invitations/{inviteCode}", "/api/v1/invitations/{inviteCode}/tree").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/invitations/{inviteCode}/join").permitAll()
                        // Public: previewing and redeeming a one-time position link code (US-19)
                        .requestMatchers(HttpMethod.GET, "/api/v1/position-links/{inviteCode}").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/position-links/{inviteCode}/claim").permitAll()
                        // Public: Payment Webhook for VietQR payments (US-53)
                        .requestMatchers(HttpMethod.POST, "/api/v1/contributions/vietqr/webhook", "/api/contributions/vietqr/webhook").permitAll()
                        // Join requests management (US-17 Tasks 3 & 5)
                        .requestMatchers("/api/v1/join-requests/**").authenticated()
                        // Swagger & Documentation (restricted by app.swagger.enabled, disabled in prod)
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").access((authentication, context) ->
                                new org.springframework.security.authorization.AuthorizationDecision(swaggerEnabled))
                        // NFR-01 / US-61: Defense-in-depth blocking all HTTP mutation verbs on immutable ledger endpoints
                        .requestMatchers(HttpMethod.PUT, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        .requestMatchers(HttpMethod.PATCH, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        .requestMatchers(HttpMethod.DELETE, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        // S4-06: Restrict all system admin endpoints strictly to ROLE_ADMIN
                        .requestMatchers("/api/v1/admin/**", "/api/admin/**").hasRole("ADMIN")
                        // Any other request must be authenticated
                        .anyRequest().authenticated()
                )
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new LedgerImmutabilityHttpFilter(), JwtAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public org.springframework.web.cors.CorsConfigurationSource corsConfigurationSource() {
        List<String> allowedOrigins = Arrays.stream(
                        (allowedOriginsRaw != null ? allowedOriginsRaw : "").split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty() && !"*".equals(s))
                .map(origin -> origin.contains("://") ? origin : "https://" + origin)
                .toList();
        if (allowedOrigins.isEmpty()) {
            allowedOrigins = List.of("http://localhost:3000", "http://localhost:8080");
        }

        org.springframework.web.cors.CorsConfiguration ledgerCorsConfig = new org.springframework.web.cors.CorsConfiguration();
        ledgerCorsConfig.setAllowedOrigins(allowedOrigins);
        ledgerCorsConfig.setAllowedMethods(java.util.List.of("GET", "POST", "HEAD", "OPTIONS"));
        ledgerCorsConfig.setAllowedHeaders(java.util.List.of("*"));
        ledgerCorsConfig.setAllowCredentials(true);

        org.springframework.web.cors.CorsConfiguration configuration = new org.springframework.web.cors.CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(java.util.List.of("*"));
        configuration.setAllowCredentials(true);

        org.springframework.web.cors.UrlBasedCorsConfigurationSource source = new org.springframework.web.cors.UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/ledger", ledgerCorsConfig);
        source.registerCorsConfiguration("/api/ledger/**", ledgerCorsConfig);
        source.registerCorsConfiguration("/api/v1/ledger", ledgerCorsConfig);
        source.registerCorsConfiguration("/api/v1/ledger/**", ledgerCorsConfig);
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}

package com.familyfund.core.config;

import com.familyfund.core.security.JwtAuthenticationEntryPoint;
import com.familyfund.core.security.JwtAuthenticationFilter;
import com.familyfund.core.security.LedgerImmutabilityHttpFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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
                        // Public: Auth endpoints (registration, login, refresh token)
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-creator").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-otp/send").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/register-otp/verify").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/login").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/refresh-token").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/password-recovery/reset").permitAll()
                        // Public: Previewing invitation, viewing onboarding tree, and submitting join request (US-17)
                        .requestMatchers(HttpMethod.GET, "/api/v1/invitations/manage").hasAnyRole("CLAN_HEAD", "ADMIN")
                        .requestMatchers(HttpMethod.GET, "/api/v1/invitations/{inviteCode}", "/api/v1/invitations/{inviteCode}/tree").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/invitations/{inviteCode}/join").permitAll()
                        // Public: previewing and redeeming a one-time position link code (US-19)
                        .requestMatchers(HttpMethod.GET, "/api/v1/position-links/{inviteCode}").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/position-links/{inviteCode}/claim").permitAll()
                        // Public: Payment Webhook for VietQR payments (US-53)
                        .requestMatchers(HttpMethod.POST, "/api/v1/contributions/vietqr/webhook", "/api/contributions/vietqr/webhook").permitAll()
                        // Join requests management (US-17 Tasks 3 & 5)
                        .requestMatchers("/api/v1/join-requests/**").authenticated()
                        // Swagger & Documentation
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // NFR-01 / US-61: Defense-in-depth blocking all HTTP mutation verbs on immutable ledger endpoints
                        .requestMatchers(HttpMethod.PUT, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        .requestMatchers(HttpMethod.PATCH, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        .requestMatchers(HttpMethod.DELETE, "/api/ledger", "/api/ledger/**", "/api/v1/ledger", "/api/v1/ledger/**").denyAll()
                        // Any other request must be authenticated
                        .anyRequest().authenticated()
                )
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new LedgerImmutabilityHttpFilter(), JwtAuthenticationFilter.class);

        return http.build();
    }

    @Bean
    public org.springframework.web.cors.CorsConfigurationSource corsConfigurationSource() {
        org.springframework.web.cors.CorsConfiguration ledgerCorsConfig = new org.springframework.web.cors.CorsConfiguration();
        ledgerCorsConfig.setAllowedOriginPatterns(java.util.List.of("*"));
        ledgerCorsConfig.setAllowedMethods(java.util.List.of("GET", "POST", "HEAD", "OPTIONS"));
        ledgerCorsConfig.setAllowedHeaders(java.util.List.of("*"));
        ledgerCorsConfig.setAllowCredentials(true);

        org.springframework.web.cors.CorsConfiguration configuration = new org.springframework.web.cors.CorsConfiguration();
        configuration.setAllowedOriginPatterns(java.util.List.of("*"));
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

package com.familyfund.openapi;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springdoc.core.models.GroupedOpenApi;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

/** Private generation metadata. No production scanning, API behavior or DTO overrides. */
@TestConfiguration(proxyBeanMethods = false)
public class OpenApiGenerationConfiguration {
    static final java.util.concurrent.atomic.AtomicInteger DOMAIN_EVENTS = new java.util.concurrent.atomic.AtomicInteger();

    @Bean
    static org.springframework.context.ApplicationListener<org.springframework.context.ApplicationEvent> api01EventAudit() {
        return event -> {
            Object value = event instanceof org.springframework.context.PayloadApplicationEvent<?> p ? p.getPayload() : event;
            if (value.getClass().getName().startsWith("com.familyfund.")) DOMAIN_EVENTS.incrementAndGet();
        };
    }
    @Bean
    OpenAPI api01Metadata() {
        return new OpenAPI().info(new Info().title("Family Management Fund API (familyfund-api)").version("1.0.0"))
                .servers(List.of(new Server().url("/")))
                .components(new Components().addSecuritySchemes("BearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")));
    }

    @Bean
    GroupedOpenApi api01PrivateCandidate() {
        return GroupedOpenApi.builder().group("api01-private").packagesToScan("com.familyfund")
                .pathsToMatch("/api/v1/**")
                .addOpenApiCustomizer(api -> {
                    OpenApiContractMetadata.verifyUnappliedLedger();
                    var identities = new HashSet<String>();
                    api.getPaths().forEach((path, item) -> item.readOperationsMap().forEach((method, operation) -> {
                        // Path/method identity is independent of bean registration and overload ordering.
                        String key = method.name() + " " + path;
                        try {
                            String suffix = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                                    .digest(key.getBytes(StandardCharsets.UTF_8))).substring(0, 16);
                            String id = method.name().toLowerCase(java.util.Locale.ROOT) + "_" + suffix;
                            if (!identities.add(id)) throw new IllegalStateException("Operation identity collision");
                            operation.setOperationId(id);
                        } catch (java.security.NoSuchAlgorithmException e) {
                            throw new IllegalStateException("Required digest unavailable");
                        }
                    }));
                    api.setServers(List.of(new Server().url("/")));
                }).build();
    }
}

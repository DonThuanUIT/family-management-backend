package com.familyfund.openapi;

import com.familyfund.FamilyfundApiApplication;
import com.familyfund.core.dto.ApiResponse;
import com.familyfund.core.security.JwtAuthenticationFilter;
import com.familyfund.core.storage.SupabaseStorageAdapter;
import com.familyfund.core.tenant.TenantFilter;
import com.familyfund.notification.internal.push.LoggingPushNotificationSender;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Tag("integration")
@SpringBootTest(classes = FamilyfundApiApplication.class, webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@AutoConfigureMockMvc(addFilters = true)
@Import(OpenApiGenerationConfiguration.class)
@TestPropertySource("classpath:openapi-generation.properties")
class OpenApiGenerationTest {
    @Autowired MockMvc mvc;
    @Autowired ConfigurableApplicationContext context;
    @Autowired ObjectMapper applicationMapper;
    @MockitoSpyBean SupabaseStorageAdapter storage;
    @MockitoSpyBean LoggingPushNotificationSender push;
    @MockitoSpyBean TenantFilter tenantFilter;
    @MockitoSpyBean JwtAuthenticationFilter jwtFilter;

    @Test
    void generatePrivateContractFromFullGuardedApplication() throws Exception {
        assertEquals(java.util.Set.of("isolated-test"), java.util.Set.of(context.getEnvironment().getActiveProfiles()));
        assertFalse(context.getClass().getName().contains("ServletWebServerApplicationContext"));
        assertFalse(context.getBeansOfType(SecurityFilterChain.class).isEmpty());
        assertTrue(org.springframework.core.io.support.SpringFactoriesLoader
                .forDefaultResourceLocation(getClass().getClassLoader())
                .load(org.springframework.test.context.ContextCustomizerFactory.class).stream()
                .anyMatch(f -> f.getClass().getName().equals("com.familyfund.testsupport.IsolatedDatabaseContextCustomizerFactory")));
        var target = com.familyfund.testsupport.IsolatedDatabasePolicy.target(System.getenv());
        // Re-check actual effective target and independent Docker inspection after startup as evidence.
        com.familyfund.testsupport.IsolatedDatabasePolicy.validate(context.getEnvironment(), target,
                () -> com.familyfund.testsupport.IsolatedDatabasePolicy.inspectDocker(target));

        int scheduled = context.getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).values().stream()
                .mapToInt(p -> p.getScheduledTasks().size()).sum();
        assertEquals(0, scheduled, () -> "Generation must not register background jobs: " + context
                .getBeansOfType(ScheduledAnnotationBeanPostProcessor.class).values().stream()
                .flatMap(p -> p.getScheduledTasks().stream()).map(t -> t.getTask().getRunnable().toString()).toList());
        for (String name : List.of("taskDeadlineScheduler", "deathAnniversaryScheduler", "advanceVoucherOverdueScheduler",
                "mediaCleanupWorker", "notificationInboxListener", "fcmPushConfig")) assertFalse(context.containsBean(name), name);
        assertEquals("log", context.getEnvironment().getProperty("app.notification.push.provider"));
        assertEquals("https://storage.example.invalid", context.getEnvironment().getProperty("app.storage.supabase-url"));
        assertTrue(context.getBeansOfType(org.springframework.ai.vectorstore.VectorStore.class).isEmpty(), "No PgVector initialization");
        assertFalse(context.containsBean("moments"));

        var envelope = applicationMapper.readTree(applicationMapper.writeValueAsString(ApiResponse.success(null)));
        assertTrue(envelope.path("success").asBoolean());
        assertFalse(envelope.has("data"));
        assertFalse(envelope.has("errors"));
        assertFalse(envelope.has("code"));
        assertTrue(envelope.has("timestamp"));

        var response = mvc.perform(get("/v3/api-docs/api01-private")).andExpect(status().isOk()).andReturn().getResponse();
        byte[] specification = response.getContentAsByteArray();
        var mapper = JsonMapper.builder().build();
        var document = mapper.readTree(specification);
        assertTrue(document.path("openapi").asText().startsWith("3.0."));
        assertEquals("1.0.0", document.path("info").path("version").asText());
        assertEquals("/", document.path("servers").get(0).path("url").asText());
        assertTrue(document.path("paths").size() > 0);
        verify(tenantFilter, atLeastOnce()).doFilter(any(), any(), any());
        verify(jwtFilter, atLeastOnce()).doFilter(any(), any(), any());
        verifyNoInteractions(storage, push);
        assertEquals(0, OpenApiGenerationConfiguration.DOMAIN_EVENTS.get());

        var rows = new ArrayList<Map<String, Object>>();
        var controllers = new TreeSet<String>();
        var primary = new TreeSet<String>();
        var legacy = new TreeSet<String>();
        int expanded = 0;
        var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        for (var entry : mapping.getHandlerMethods().entrySet()) {
            var info = entry.getKey(); var handler = entry.getValue();
            boolean application = handler.getBeanType().getName().startsWith("com.familyfund.")
                    && AnnotatedElementUtils.hasAnnotation(handler.getBeanType(), RestController.class);
            var methods = info.getMethodsCondition().getMethods().stream().map(Enum::name).sorted().toList();
            if (methods.isEmpty()) methods = List.of("*");
            var authorization = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), PreAuthorize.class);
            if (authorization == null) authorization = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), PreAuthorize.class);
            for (String path : new TreeSet<>(info.getPatternValues())) for (String method : methods) {
                String key = method + " " + path.replaceAll("\\{[^}]+}", "{}");
                if (application) {
                    controllers.add(handler.getBeanType().getName()); expanded++;
                    (path.startsWith("/api/v1/") ? primary : legacy).add(key);
                }
                var row = new LinkedHashMap<String, Object>();
                row.put("controller", handler.getBeanType().getName());
                row.put("handler", handler.getMethod().toGenericString());
                row.put("path", path); row.put("method", method);
                row.put("consumes", info.getConsumesCondition().getConsumableMediaTypes().stream().map(Object::toString).sorted().toList());
                row.put("produces", info.getProducesCondition().getProducibleMediaTypes().stream().map(Object::toString).sorted().toList());
                row.put("params", info.getParamsCondition().toString()); row.put("headers", info.getHeadersCondition().toString());
                row.put("conditions", info.toString());
                row.put("classification", !application ? "framework" : path.startsWith("/api/v1/") ? "primary-candidate-private" : "legacy-alias");
                row.put("authorizationExpression", authorization == null ? "not-inferred" : authorization.value());
                row.put("urlSecurityClassification", application ? urlSecurityClassification(method, path) : "framework");
                rows.add(row);
            }
        }
        rows.sort(java.util.Comparator.comparing(r -> r.get("method") + " " + r.get("path") + " " + r.get("handler")));
        assertTrue(controllers.stream().anyMatch(c -> c.endsWith(".media.MemberMediaController")));
        assertTrue(primary.size() > 0);
        String runId = mapper.readTree(Files.readString(target.manifest())).path("runId").asText();
        assertTrue(runId.matches("[a-z0-9][a-z0-9_-]{7,47}"));
        Path out = Path.of("build", "openapi", runId);
        assertFalse(Files.exists(out), "Refuse stale generation output");
        Files.createDirectories(out);
        Files.write(out.resolve("openapi.json"), specification);
        Files.writeString(out.resolve("inventory.json"), mapper.writeValueAsString(Map.of(
                "controllers", controllers, "expandedDeclarations", expanded, "primaryUnique", primary.size(),
                "legacyUnique", legacy.size(), "mappings", rows, "runId", runId)), StandardCharsets.UTF_8);
        Files.writeString(out.resolve("context-evidence.json"), mapper.writeValueAsString(Map.of(
                "profile", "isolated-test", "scheduledTasks", scheduled, "domainEvents", 0,
                "storageCalls", 0, "pushCalls", 0, "securityFiltersObserved", true,
                "guardFactoryLoaded", true, "independentTargetRecheck", true,
                "mockWebContext", context.getClass().getSimpleName(), "runtimeArtifacts", Map.of(
                        "applicationMapperClass", applicationMapper.getClass().getName(),
                        "jackson3", artifact(ObjectMapper.class),
                        "jackson2Available", artifact(Class.forName("com.fasterxml.jackson.databind.ObjectMapper")),
                        "swaggerSchemaAnnotation", artifact(io.swagger.v3.oas.annotations.media.Schema.class),
                        "springFramework", artifact(org.springframework.core.SpringVersion.class),
                        "springSecurity", artifact(org.springframework.security.core.Authentication.class)))), StandardCharsets.UTF_8);
        Files.writeString(out.resolve("generation-result.json"), mapper.writeValueAsString(Map.of(
                "status", "PASS", "runId", runId, "specSha256", HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(specification)))), StandardCharsets.UTF_8);
    }

    private String urlSecurityClassification(String method, String path) {
        var request = new org.springframework.mock.web.MockHttpServletRequest(method, path);
        request.setServletPath(path);
        var chain = context.getBeansOfType(SecurityFilterChain.class).values().stream().filter(c -> c.matches(request)).findFirst().orElseThrow();
        var manager = chain.getFilters().stream()
                .filter(f -> f instanceof org.springframework.security.web.access.intercept.AuthorizationFilter)
                .map(f -> ((org.springframework.security.web.access.intercept.AuthorizationFilter) f).getAuthorizationManager()).findFirst().orElseThrow();
        var anonymous = new org.springframework.security.authentication.AnonymousAuthenticationToken("api01", "anonymous",
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ANONYMOUS")));
        var decision = manager.authorize(() -> anonymous, request);
        if (decision != null && decision.isGranted()) return "public-url-policy";
        var authenticated = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("api01", null,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_API01_UNRELATED")));
        decision = manager.authorize(() -> authenticated, request);
        if (decision != null && decision.isGranted()) return "authenticated-url-policy";
        var admin = new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("api01", null,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"),
                        new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_CLAN_HEAD")));
        decision = manager.authorize(() -> admin, request);
        return decision != null && decision.isGranted() ? "role-restricted-url-policy" : "denied-or-unclassified-url-policy";
    }

    private static String artifact(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).getFileName().toString();
    }
}

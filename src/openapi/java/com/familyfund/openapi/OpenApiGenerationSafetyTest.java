package com.familyfund.openapi;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestContextManager;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.beans.factory.config.InstantiationAwareBeanPostProcessor;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

/** Each negative bootstrap gets a fresh JVM/environment and the globally registered CI-01 hook. */
@Tag("unit")
public class OpenApiGenerationSafetyTest {
    private static final AtomicInteger attempts = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    @Import({org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class,
            org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration.class})
    static class ProbeConfiguration {
        @Bean static InstantiationAwareBeanPostProcessor connectionCanary() {
            return new InstantiationAwareBeanPostProcessor() {
                @Override public Object postProcessBeforeInstantiation(Class<?> type, String name) {
                    if (javax.sql.DataSource.class.isAssignableFrom(type) || org.flywaydb.core.Flyway.class.isAssignableFrom(type)) {
                        attempts.incrementAndGet();
                        throw new IllegalStateException("CANARY: guard did not deny before database construction");
                    }
                    return null;
                }
            };
        }
    }

    public static class Properties implements ApplicationContextInitializer<ConfigurableApplicationContext> {
        @Override public void initialize(ConfigurableApplicationContext context) {
            String scenario = System.getProperty("api01.scenario");
            var properties = new HashMap<String, Object>();
            properties.put("spring.datasource.url", "jdbc:postgresql://127.0.0.1:15432/fmtest_negative01");
            properties.put("spring.datasource.username", "fmtest");
            properties.put("spring.datasource.password", System.getenv().getOrDefault("FM_TEST_PASSWORD", "unverified"));
            properties.put("spring.datasource.driver-class-name", "org.postgresql.Driver");
            if (scenario.equals("datasource-override")) properties.put("spring.datasource.url", "jdbc:postgresql://127.0.0.1:1/forbidden");
            if (scenario.equals("flyway-override")) properties.put("spring.flyway.url", "jdbc:postgresql://127.0.0.1:1/forbidden");
            if (scenario.equals("config-import")) properties.put("spring.config.import", "optional:classpath:forbidden.properties");
            context.getEnvironment().setActiveProfiles(scenario.equals("unsupported-profile") ? "development" : "isolated-test");
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("api01-negative", properties));
        }
    }

    @ContextConfiguration(classes = ProbeConfiguration.class, initializers = Properties.class)
    static class ProbeFixture { }

    @ParameterizedTest
    @ValueSource(strings = {"outside-launcher", "invalid-manifest", "remote-host", "unverified-container",
            "datasource-override", "flyway-override", "unsupported-profile", "config-import"})
    void negativeGenerationBootstrapHasZeroDatabaseConstruction(String scenario) throws Exception {
        Path manifest = Files.createTempFile("api01-negative-", ".json");
        try {
            var mapper = JsonMapper.builder().build();
            var values = new HashMap<String, Object>(Map.of("version", 1, "host", "127.0.0.1", "port", 15432,
                    "database", "fmtest_negative01", "username", "fmtest", "runId", "negative01",
                    "containerId", "0".repeat(64), "imageId", "sha256:" + "0".repeat(64)));
            if (scenario.equals("remote-host")) values.put("host", "example.invalid");
            Files.writeString(manifest, scenario.equals("invalid-manifest") ? "{" : mapper.writeValueAsString(values));
            String java = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
            Path argumentFile = Files.createTempFile("api01-negative-", ".args");
            String classpath = Files.readString(Path.of(System.getProperty("api01.child.classpathFile")));
            Files.writeString(argumentFile, "-Dapi01.scenario=" + scenario + "\n-cp\n\""
                    + classpath.replace("\\", "\\\\").replace("\"", "\\\"") + "\"\n" + getClass().getName());
            var builder = new ProcessBuilder(java, "@" + argumentFile);
            var inherited = new HashMap<>(builder.environment());
            builder.environment().clear();
            var allowed = Set.of("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR", "HOME", "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL");
            inherited.forEach((k, v) -> { if (allowed.contains(k.toUpperCase())) builder.environment().put(k, v); });
            if (!scenario.equals("outside-launcher")) {
                builder.environment().put("FM_TEST_MANIFEST", manifest.toString());
                builder.environment().put("FM_TEST_PASSWORD", "a".repeat(64));
            }
            // Redirect to private temp file to avoid pipe deadlock; never echo arbitrary bootstrap logs.
            Path log = Files.createTempFile("api01-negative-", ".log");
            try {
                builder.redirectErrorStream(true).redirectOutput(log.toFile());
                var process = builder.start();
                if (!process.waitFor(60, TimeUnit.SECONDS)) { process.destroyForcibly(); fail("Negative bootstrap timed out"); }
                assertEquals(0, process.exitValue(), "Negative bootstrap must prove CI-01 denial");
                assertTrue(Files.readString(log).contains("API01_DENIED_ZERO_CONSTRUCTION " + scenario));
            } finally { Files.deleteIfExists(log); Files.deleteIfExists(argumentFile); }
        } finally { Files.deleteIfExists(manifest); }
    }

    public static void main(String[] args) {
        try {
            Throwable failure;
            try {
                new TestContextManager(ProbeFixture.class).getTestContext().getApplicationContext();
                System.exit(2); return;
            } catch (Throwable caught) { failure = caught; }
            while (failure.getCause() != null) failure = failure.getCause();
            if (failure.getMessage() == null || !failure.getMessage().startsWith("CI-01:") || attempts.get() != 0) {
                System.exit(3); return;
            }
            System.out.println("API01_DENIED_ZERO_CONSTRUCTION " + System.getProperty("api01.scenario"));
        } catch (Throwable ignored) { System.exit(4); }
    }
}

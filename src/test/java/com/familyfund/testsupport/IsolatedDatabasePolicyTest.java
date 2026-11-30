package com.familyfund.testsupport;

import org.junit.jupiter.api.Tag;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.env.MockEnvironment;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

@Tag("unit")
class IsolatedDatabasePolicyTest {
    static class ConnectionChangingCustomizer implements org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer {
        static final AtomicInteger constructed = new AtomicInteger();
        ConnectionChangingCustomizer() { constructed.incrementAndGet(); }
        @Override public void customize(org.flywaydb.core.api.configuration.FluentConfiguration configuration) {
            throw new AssertionError("Unsupported customizer must never execute");
        }
    }

    @Test void arbitraryFlywayCustomizerIsRejectedBeforeConstruction() {
        var factory = new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        factory.registerBeanDefinition("connectionChangingCustomizer",
                new org.springframework.beans.factory.support.RootBeanDefinition(ConnectionChangingCustomizer.class));
        assertThrows(IllegalStateException.class,
                () -> IsolatedDatabaseContextCustomizerFactory.requireSafeFlywayCustomizers(factory));
        assertEquals(0, ConnectionChangingCustomizer.constructed.get());
    }
    private final IsolatedDatabasePolicy.Target target = new IsolatedDatabasePolicy.Target(Path.of("synthetic.json"),
            "jdbc:postgresql://127.0.0.1:55432/fmtest_0123456789abcdef", "fmtest", "a".repeat(64));

    private MockEnvironment safe() {
        MockEnvironment env = new MockEnvironment();
        env.setActiveProfiles("isolated-test");
        return env.withProperty("spring.datasource.url", target.url())
                .withProperty("spring.datasource.username", target.username())
                .withProperty("spring.datasource.password", target.password())
                .withProperty("spring.datasource.driver-class-name", "org.postgresql.Driver");
    }

    @Test void noMetadataFailsWithoutConnection() {
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.target(Map.of()));
    }

    @Test void gradleTestWorkerDoesNotReceiveAmbientServiceConfiguration() {
        for (String key : new String[]{"DB_PASSWORD", "DB_USER", "SPRING_DATASOURCE_URL",
                "SPRING_APPLICATION_JSON", "SUPABASE_SERVICE_ROLE_KEY", "SUPABASE_LIVE_TEST",
                "JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS"}) {
            assertNull(System.getenv(key), "Ambient key must not reach the test worker: " + key);
        }
        assertEquals("isolated-test", System.getProperty("spring.profiles.active"));
    }

    @Test void matchingConfigurationStillRequiresIndependentInspection() {
        AtomicInteger inspected = new AtomicInteger();
        IsolatedDatabasePolicy.validate(safe(), target, inspected::incrementAndGet);
        assertEquals(1, inspected.get());
        assertThrows(IllegalStateException.class,
                () -> IsolatedDatabasePolicy.validate(safe(), target, () -> { throw new IllegalStateException(); }));
    }

    @ParameterizedTest
    @ValueSource(strings = {"jdbc:postgresql://example.invalid:5432/shared", "jdbc:postgresql://127.0.0.1:5432/shared",
            "jdbc:postgresql://127.0.0.1:55432/fmtest_0123456789abcdef?socketFactory=unsafe",
            "jdbc:postgresql://127.0.0.1:55432,example.invalid:5432/shared"})
    void unsafeEffectiveTargetRejectedBeforeInspection(String url) {
        AtomicInteger inspected = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.validate(
                safe().withProperty("spring.datasource.url", url), target, inspected::incrementAndGet));
        assertEquals(0, inspected.get());
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.flyway.url", "spring.flyway.user", "spring.flyway.password",
            "spring.datasource.jndi-name", "spring.datasource.type", "spring.datasource.hikari.jdbc-url",
            "spring.datasource.hikari.data-source-class-name", "spring.datasource.hikari.data-source-properties.serverName",
            "spring.datasource.hikari.username", "spring.datasource.hikari.password", "spring.flyway.jdbc-properties.serverName",
            "spring.jpa.properties.jakarta.persistence.jdbc.url", "spring.jpa.properties.hibernate.connection.url",
            "spring.config.import", "spring.config.location"})
    void alternativeConfigurationRejectedBeforeInspection(String key) {
        AtomicInteger inspected = new AtomicInteger();
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.validate(
                safe().withProperty(key, "synthetic-unsafe"), target, inspected::incrementAndGet));
        assertEquals(0, inspected.get());
    }

    @Test void profileAndCredentialMismatchRejectedBeforeInspection() {
        AtomicInteger inspected = new AtomicInteger();
        MockEnvironment env = safe();
        env.setActiveProfiles("development");
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.validate(env, target, inspected::incrementAndGet));
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.validate(
                safe().withProperty("spring.datasource.username", "shared"), target, inspected::incrementAndGet));
        assertThrows(IllegalStateException.class, () -> IsolatedDatabasePolicy.validate(
                safe().withProperty("spring.datasource.password", "wrong"), target, inspected::incrementAndGet));
        assertEquals(0, inspected.get());
    }
}

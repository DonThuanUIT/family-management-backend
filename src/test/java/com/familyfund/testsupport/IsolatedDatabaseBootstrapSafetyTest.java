package com.familyfund.testsupport;

import org.junit.jupiter.api.Tag;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.flywaydb.core.Flyway;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

@Tag("unit")
class IsolatedDatabaseBootstrapSafetyTest {
    private static final AtomicInteger connections = new AtomicInteger();
    private static final AtomicInteger datasourceConstructions = new AtomicInteger();
    private static final AtomicInteger flywayConstructions = new AtomicInteger();

    @TestConfiguration(proxyBeanMethods = false)
    static class UnsafeConfiguration {
        @Bean DataSource dataSource() {
            datasourceConstructions.incrementAndGet();
            return new AbstractDataSource() {
                @Override public Connection getConnection() throws SQLException {
                    connections.incrementAndGet();
                    throw new SQLException("Synthetic connection canary must never execute");
                }
                @Override public Connection getConnection(String user, String password) throws SQLException {
                    return getConnection();
                }
            };
        }
        @Bean Flyway flyway(DataSource source) throws SQLException {
            flywayConstructions.incrementAndGet();
            source.getConnection();
            return Flyway.configure().dataSource(source).load();
        }
    }

    @SpringJUnitConfig(UnsafeConfiguration.class)
    static class UnsafeFixture {
        @DynamicPropertySource static void override(DynamicPropertyRegistry registry) {
            registry.add("spring.datasource.url", () -> "jdbc:postgresql://example.invalid:5432/shared");
        }
    }

    @Test void globallyRegisteredHookStopsContextBeforeDatasourceFlywayAndConnection() {
        connections.set(0);
        datasourceConstructions.set(0);
        flywayConstructions.set(0);
        var manager = new TestContextManager(UnsafeFixture.class);
        Exception failure = assertThrows(Exception.class, () -> manager.getTestContext().getApplicationContext());
        Throwable cause = failure;
        while (cause.getCause() != null) cause = cause.getCause();
        assertTrue(cause.getMessage().startsWith("CI-01:"));
        assertEquals(0, datasourceConstructions.get());
        assertEquals(0, flywayConstructions.get());
        assertEquals(0, connections.get(), "No JDBC attempt is allowed in a negative safety test");
    }
}

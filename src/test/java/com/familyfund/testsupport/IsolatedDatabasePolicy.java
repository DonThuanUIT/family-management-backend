package com.familyfund.testsupport;

import org.springframework.core.env.ConfigurableEnvironment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Test-only policy. Neither manifest parsing nor Docker inspection opens a JDBC connection. */
public final class IsolatedDatabasePolicy {
    private IsolatedDatabasePolicy() { }

    public record Target(Path manifest, String url, String username, String password) { }

    public static IllegalStateException denied() {
        // Never attach a cause containing Docker Config.Env, a URL or a password.
        return new IllegalStateException("CI-01: verified disposable database required; use scripts/test-db.py");
    }

    public static Target target(Map<String, String> environment) {
        try {
            String file = environment.get("FM_TEST_MANIFEST");
            String password = environment.getOrDefault("FM_TEST_PASSWORD", "");
            if (file == null || !password.matches("[0-9a-f]{64}")) throw denied();
            Path path = Path.of(file).toAbsolutePath();
            if (Files.size(path) > 8192) throw denied();
            JsonNode data = JsonMapper.builder().build().readTree(Files.readString(path));
            String host = data.path("host").asText();
            String database = data.path("database").asText();
            String user = data.path("username").asText();
            int port = data.path("port").asInt();
            if (data.path("version").asInt() != 1 || !host.equals("127.0.0.1")
                    || port < 1024 || port > 65535 || !database.matches("fmtest_[a-z0-9_]{8,40}")
                    || !user.equals("fmtest") || !data.path("runId").asText().matches("[a-z0-9][a-z0-9_-]{7,47}")
                    || !data.path("containerId").asText().matches("[0-9a-f]{64}")
                    || !data.path("imageId").asText().matches("sha256:[0-9a-f]{64}")) throw denied();
            return new Target(path, "jdbc:postgresql://127.0.0.1:" + port + "/" + database, user, password);
        } catch (Exception ignored) {
            throw denied();
        }
    }

    public static void validate(ConfigurableEnvironment env, Target target, Runnable inspectDocker) {
        try {
            if (!Set.of(env.getActiveProfiles()).equals(Set.of("isolated-test"))) throw denied();
            if (!target.url().equals(env.getProperty("spring.datasource.url"))
                    || !target.username().equals(env.getProperty("spring.datasource.username"))
                    || !target.password().equals(env.getProperty("spring.datasource.password"))
                    || !"org.postgresql.Driver".equals(env.getProperty("spring.datasource.driver-class-name"))) throw denied();
            // Reject alternate connection routes instead of letting their precedence bypass the policy.
            for (String key : new String[]{"spring.datasource.jndi-name", "spring.datasource.type",
                    "spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.data-source-class-name",
                    "spring.datasource.hikari.data-source-j-n-d-i", "spring.flyway.url", "spring.flyway.user",
                    "spring.flyway.password", "spring.config.import", "spring.config.location",
                    "spring.config.additional-location", "spring.jpa.properties.jakarta.persistence.jdbc.url",
                    "spring.jpa.properties.javax.persistence.jdbc.url", "spring.jpa.properties.hibernate.connection.url",
                    "spring.jpa.properties.hibernate.connection.datasource"}) {
                if (env.containsProperty(key)) throw denied();
            }
            // Hikari's nested data-source-properties could override the underlying driver's host/user.
            for (var source : env.getPropertySources()) {
                if (source instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable) {
                    for (String name : enumerable.getPropertyNames()) {
                        String normalized = name.toLowerCase().replace('_', '.').replace("-", "");
                        if (normalized.startsWith("spring.datasource.hikari.")
                                || normalized.startsWith("spring.flyway.jdbcproperties")
                                || normalized.startsWith("spring.jpa.properties.hibernate.connection.")) throw denied();
                    }
                }
            }
            inspectDocker.run();
        } catch (Exception ignored) {
            throw denied();
        }
    }

    public static void inspectDocker(Target target) {
        try {
            String python = System.getProperty("os.name").startsWith("Windows") ? "python.exe" : "python3";
            ProcessBuilder builder = new ProcessBuilder(python, "-B", "scripts/test-db.py", "check",
                    "--manifest", target.manifest().toString());
            // The helper captures Docker output internally; never inherit it into test reports.
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = builder.start();
            if (!process.waitFor(Duration.ofSeconds(45).toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly();
                throw denied();
            }
            if (process.exitValue() != 0) throw denied();
        } catch (Exception ignored) {
            throw denied();
        }
    }
}

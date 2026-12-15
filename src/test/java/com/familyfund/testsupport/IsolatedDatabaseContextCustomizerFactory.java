package com.familyfund.testsupport;

import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.env.MapPropertySource;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

/** Loaded globally by Spring TestContext; production classpath is unaffected. */
public final class IsolatedDatabaseContextCustomizerFactory implements ContextCustomizerFactory {
    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
            List<ContextConfigurationAttributes> attributes) {
        return new SafetyCustomizer();
    }

    private record SafetyCustomizer() implements ContextCustomizer {
        @Override
        public void customizeContext(org.springframework.context.ConfigurableApplicationContext context,
                org.springframework.test.context.MergedContextConfiguration configuration) {
            if (System.getenv("FM_TEST_MANIFEST") != null) {
                var target = IsolatedDatabasePolicy.target(System.getenv());
                context.getEnvironment().getPropertySources().addLast(new MapPropertySource("ci01-target",
                        Map.of("fm.test.url", target.url(), "fm.test.username", target.username())));
            }
            // Executes after configuration definitions/property sources exist, before singleton creation.
            context.addBeanFactoryPostProcessor(factory -> guard(factory, context.getEnvironment()));
        }
    }

    public static void guard(ConfigurableListableBeanFactory factory,
            org.springframework.core.env.ConfigurableEnvironment environment) {
        String[] sources = factory.getBeanNamesForType(DataSource.class, true, false);
        String[] flyways = factory.getBeanNamesForType(org.flywaydb.core.Flyway.class, true, false);
        if (sources.length == 0 && flyways.length == 0) return; // DB-free MVC/security contexts.
        var target = IsolatedDatabasePolicy.target(System.getenv());
        requireApprovedFactories(factory,sources,flyways);
        IsolatedDatabasePolicy.validate(environment, target, () -> IsolatedDatabasePolicy.inspectDocker(target));
    }

    static void requireApprovedFactories(ConfigurableListableBeanFactory factory,String[] sources,String[] flyways) {
        // Only the audited Boot/Hikari route is supported. Custom factories need a separate review.
        if (sources.length != 1 || !sources[0].equals("dataSource")) throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.DATASOURCE_COUNT);
        var definition = factory.getBeanDefinition("dataSource");
        String owner = definition.getFactoryBeanName();
        if (owner == null || !owner.startsWith("org.springframework.boot.jdbc.autoconfigure.DataSourceConfiguration$Hikari")) {
            throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.DATASOURCE_FACTORY);
        }
        for (String name : flyways) {
            String flywayOwner = factory.getBeanDefinition(name).getFactoryBeanName();
            if (flywayOwner == null || !flywayOwner.startsWith(
                    "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration$FlywayConfiguration")) {
                throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.FLYWAY_FACTORY);
            }
        }
        // Boot connection-details beans can override datasource properties; allow only defaults.
        requireDefaultFactory(factory, org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails.class,
                "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration$PooledDataSourceConfiguration");
        requireDefaultFactory(factory, org.springframework.boot.flyway.autoconfigure.FlywayConnectionDetails.class,
                "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration$FlywayConfiguration");
        requireSafeFlywayCustomizers(factory);
    }

    static void requireSafeFlywayCustomizers(ConfigurableListableBeanFactory factory) {
        for (String name : factory.getBeanNamesForType(
                org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer.class, true, false)) {
            var definition = factory.getBeanDefinition(name);
            Class<?> type = factory.getType(name, false);
            // Boot's PostgreSQL adapter only maps transactionalLock; it cannot select a datasource.
            if (!"postgresqlFlywayConfigurationCustomizer".equals(name)
                    || !"postgresqlFlywayConfigurationCustomizer".equals(definition.getFactoryMethodName())
                    || !"org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration$FlywayConfiguration$PostgresqlConfiguration"
                        .equals(definition.getFactoryBeanName())
                    || type == null || !"org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration$PostgresqlFlywayConfigurationCustomizer"
                        .equals(type.getName())) throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.FLYWAY_CUSTOMIZER);
        }
    }

    static void requireDefaultFactory(ConfigurableListableBeanFactory factory, Class<?> type, String owner) {
        for (String name : factory.getBeanNamesForType(type, true, false)) {
            if (!owner.equals(factory.getBeanDefinition(name).getFactoryBeanName())) {
                throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.CONNECTION_DETAILS_FACTORY);
            }
        }
    }
}

package com.familyfund;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.importer.ImportOption;
import java.net.URI;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

@Tag("unit")
class ArchitectureTest {

    // ArchUnit's default Gradle patterns assume build/classes/java/test. A relocated
    // build directory must not turn integration fixtures into production dependencies.
    private static final URI TEST_OUTPUT = URI.create(ArchitectureTest.class
            .getProtectionDomain().getCodeSource().getLocation().toExternalForm());
    private static final ImportOption PRODUCTION_CLASSES = location ->
            ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                    && TEST_OUTPUT.relativize(location.asURI()).isAbsolute();
    private final ApplicationModules modules =
            ApplicationModules.of(FamilyfundApiApplication.class, PRODUCTION_CLASSES);

    @Test
    void scansProductionModulesWithoutTestFixtures() {
        assertThat(modules.contains(ArchitectureTest.class)).isFalse();
        for (String name : new String[]{"admin", "ai", "contribution", "core", "event",
                "finance", "genealogy", "identity", "notification"}) {
            assertThat(modules.getModuleByName(name)).as(name).isPresent();
        }
    }

    @Test
    @DisplayName("Verify Spring Modulith modular architecture boundaries and dependencies")
    void verifyModularity() {
        modules.verify();
    }

    @Test
    @DisplayName("Print detected Spring Modulith modules and their interfaces")
    void printModules() {
        modules.forEach(System.out::println);
    }

    @Test
    @DisplayName("Generate living documentation and PlantUML diagrams for modules")
    void writesModuleDocumentation() {
        new Documenter(modules, Documenter.Options.defaults()
                .withOutputFolder("docs/architecture/generated"))
                .writeDocumentation();
    }
}

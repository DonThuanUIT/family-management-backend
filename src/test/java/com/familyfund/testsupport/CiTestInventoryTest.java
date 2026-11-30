package com.familyfund.testsupport;

import java.lang.annotation.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.platform.commons.support.AnnotationSupport;
import static org.junit.jupiter.api.Assertions.*;

@Tag("unit")
class CiTestInventoryTest {
    @Retention(RetentionPolicy.RUNTIME) @Target(ElementType.TYPE) @Inherited @Tag("unit")
    @interface UnitFixture { }
    @UnitFixture static class BaseFixture { }
    static class ChildFixture extends BaseFixture { }

    @Test void composedInheritedTagsAreVisibleToJUnit() {
        var tags = new HashSet<String>();
        AnnotationSupport.findRepeatableAnnotations(ChildFixture.class, Tag.class).forEach(t -> tags.add(t.value()));
        assertEquals("unit", CiTestInventory.primary(tags));
    }

    @TestFactory Stream<DynamicTest> invalidEffectiveTagsFailClosed() {
        return Stream.of(Set.<String>of(), Set.of("security"), Set.of("unti"), Set.of("unit", "integration"))
                .map(tags -> DynamicTest.dynamicTest("reject " + tags,
                        () -> assertThrows(IllegalStateException.class, () -> CiTestInventory.primary(tags))));
    }

    @Nested class NestedAndMethodInheritance {
        @Test void sameInheritedPrimaryIsNotCountedTwice() {
            assertEquals("unit", CiTestInventory.primary(CiTestInventory.effective(Set.of("unit"), Set.of("unit", "security"))));
        }
        @Test void methodCannotOverrideRootEnvironment() {
            assertThrows(IllegalStateException.class,
                    () -> CiTestInventory.primary(CiTestInventory.effective(Set.of("unit"), Set.of("migration"))));
        }
    }

    @ParameterizedTest @ValueSource(strings={"", "typo", "external", "UNIT"})
    void invalidOfflineSelectionFails(String suite) {
        assertThrows(IllegalArgumentException.class, () -> CiTestInventory.validateSelection(suite));
    }

    private Map<String, Set<String>> validRoutes() {
        var routes = new HashMap<String, Set<String>>();
        CiTestInventory.PRIMARY.forEach(group -> routes.put(group, Set.of(group + "-method")));
        return routes;
    }
    private Set<String> all(Map<String, Set<String>> routes) {
        var all = new HashSet<String>(); routes.values().forEach(all::addAll); return all;
    }

    @Test void completePartitionIsAccepted() {
        var routes = validRoutes(); CiTestInventory.validatePartition(all(routes), routes);
    }
    @Test void newUnroutedExecutableIsRejected() {
        var routes = validRoutes(); var full = all(routes); full.add("new-method");
        assertThrows(IllegalStateException.class, () -> CiTestInventory.validatePartition(full, routes));
    }
    @Test void overlappingRoutesAreRejected() {
        var routes = validRoutes(); var full = all(routes); routes.put("smoke", Set.of("unit-method"));
        assertThrows(IllegalStateException.class, () -> CiTestInventory.validatePartition(full, routes));
    }
    @Test void emptyRequiredSuiteIsRejected() {
        var routes = validRoutes(); routes.put("integration", Set.of());
        assertThrows(IllegalStateException.class, () -> CiTestInventory.validatePartition(all(routes), routes));
    }
    @Test void missingOrUnknownGroupIsRejected() {
        var routes = validRoutes(); routes.remove("external"); routes.put("other", Set.of("other-method"));
        assertThrows(IllegalStateException.class, () -> CiTestInventory.validatePartition(all(routes), routes));
    }
}

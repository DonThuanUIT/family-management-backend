package com.familyfund.testsupport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.*;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import tools.jackson.databind.json.JsonMapper;

/** Discovery-only classification audit. Tags, never a class manifest, define actual routing. */
public final class CiTestInventory {
    public static final Set<String> PRIMARY = Set.of("unit", "integration", "migration", "smoke", "external");
    private static final Set<String> SECONDARY = Set.of("security", "tenant-isolation", "concurrency");
    private CiTestInventory() { }

    public static Set<String> effective(Set<String> ancestors, Set<String> own) {
        var result = new TreeSet<>(ancestors); result.addAll(own); return result;
    }

    public static String primary(Set<String> tags) {
        var unknown = new TreeSet<>(tags); unknown.removeAll(PRIMARY); unknown.removeAll(SECONDARY);
        if (!unknown.isEmpty()) throw new IllegalStateException("Unknown test tags: " + unknown);
        var groups = new TreeSet<>(tags); groups.retainAll(PRIMARY);
        if (groups.size() != 1) throw new IllegalStateException("Exactly one effective primary tag required: " + tags);
        return groups.iterator().next();
    }

    public static void validateSelection(String suite) {
        if (!Set.of("all", "unit", "integration", "migration", "smoke").contains(suite))
            throw new IllegalArgumentException("Unsupported offline suite: " + suite);
    }

    public static void validatePartition(Set<String> full, Map<String, Set<String>> routes) {
        if (!routes.keySet().equals(PRIMARY)) throw new IllegalStateException("Missing/unknown route group");
        var seen = new HashSet<String>();
        for (var route : routes.entrySet()) {
            if (route.getValue().isEmpty()) throw new IllegalStateException("Required discovered group is empty: " + route.getKey());
            for (var id : route.getValue()) if (!seen.add(id)) throw new IllegalStateException("Duplicate routing: " + id);
        }
        if (!seen.equals(full)) throw new IllegalStateException("Unrouted or unexpected descriptors");
    }

    private record Snapshot(Set<String> roots, Set<String> descriptors, Map<String, String> methods,
                            Map<String, Set<String>> memberships, int classContainers, long staticTests) { }

    private static TestPlan discover(Path root, String tag, boolean defaultRoute) {
        var builder = LauncherDiscoveryRequestBuilder.request()
                .selectors(DiscoverySelectors.selectClasspathRoots(Set.of(root)));
        if (tag != null) builder.filters(TagFilter.includeTags(tag));
        if (defaultRoute) builder.filters(TagFilter.excludeTags("external"));
        return LauncherFactory.create().discover(builder.build());
    }

    private static Snapshot snapshot(TestPlan plan, boolean validate) {
        var roots = new TreeSet<String>(); var descriptors = new TreeSet<String>();
        var methods = new TreeMap<String, String>(); var memberships = new TreeMap<String, Set<String>>();
        int classes = 0; long tests = 0;
        for (var engine : plan.getRoots()) for (var node : plan.getDescendants(engine)) {
            TestSource source = node.getSource().orElse(null);
            String clazz = source instanceof ClassSource cs ? cs.getClassName()
                    : source instanceof MethodSource ms ? ms.getClassName() : null;
            if (source instanceof ClassSource) classes++;
            if (node.isTest()) tests++;
            if (clazz != null) roots.add(clazz.split("[$]", 2)[0]);
            if (!(source instanceof MethodSource)) continue;
            // MethodSource includes parameterized/repeated templates and dynamic factories before invocation.
            String id = node.getUniqueId(); descriptors.add(id); methods.put(id, source.toString());
            if (validate) {
                var tags = new TreeSet<String>(); TestIdentifier current = node;
                while (current != null) {
                    current.getTags().forEach(t -> tags.add(t.getName()));
                    current = plan.getParent(current).orElse(null);
                }
                String group;
                try { group = primary(tags); }
                catch (IllegalStateException ex) { throw new IllegalStateException(clazz + ": " + ex.getMessage()); }
                memberships.computeIfAbsent(clazz.split("[$]", 2)[0], ignored -> new TreeSet<>()).add(group);
            }
        }
        if (validate) for (var root : roots) {
            var groups = memberships.get(root);
            if (groups == null || groups.size() != 1)
                throw new IllegalStateException("Root/nested/method classification conflict: " + root + " " + groups);
        }
        return new Snapshot(roots, descriptors, methods, memberships, classes, tests);
    }

    public static void main(String[] args) throws Exception {
        boolean snapshotOnly = args.length > 0 && args[0].equals("--snapshot-only");
        Path output = Path.of(snapshotOnly ? args[1] : "build/reports/ci-inventory/inventory.json");
        Path root = Path.of("build/classes/java/test").toAbsolutePath();
        var full = snapshot(discover(root, null, false), !snapshotOnly);
        var routes = new TreeMap<String, Set<String>>(); var groupedRoots = new TreeMap<String, Set<String>>();
        if (!snapshotOnly) {
            for (String group : PRIMARY) {
                var selected = snapshot(discover(root, group, false), true);
                routes.put(group, selected.descriptors()); groupedRoots.put(group, selected.roots());
            }
            validatePartition(full.descriptors(), routes);
            var expectedDefault = new HashSet<>(full.descriptors()); expectedDefault.removeAll(routes.get("external"));
            if (!snapshot(discover(root, null, true), true).descriptors().equals(expectedDefault))
                throw new IllegalStateException("Default non-external route is incomplete");
        }
        var report = new TreeMap<String, Object>();
        report.put("mode", snapshotOnly ? "baseline-discovery-only" : "tags-and-actual-routes-verified");
        report.put("roots", full.roots()); report.put("rootCount", full.roots().size());
        report.put("classContainers", full.classContainers()); report.put("staticTestDescriptors", full.staticTests());
        report.put("methodDescriptors", full.methods()); report.put("groups", groupedRoots);
        report.put("externalExecution", "NOT_RUN");
        Files.createDirectories(output.toAbsolutePath().getParent());
        Files.writeString(output, JsonMapper.builder().build().writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println("INVENTORY roots=" + full.roots().size() + " classContainers=" + full.classContainers()
                + " staticTests=" + full.staticTests() + " mode=" + report.get("mode"));
        groupedRoots.forEach((g, values) -> System.out.println(g + " roots=" + values.size()));
    }
}

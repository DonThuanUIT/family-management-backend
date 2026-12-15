package com.familyfund.openapi;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import javax.tools.ToolProvider;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Compilation and isolated linkage probes for both annotation artifact orders. No Spring/DB. */
class OpenApiAnnotationCompatibilityTest {
    @TempDir Path temporary;

    private List<URL> jars() throws Exception {
        var resources = getClass().getClassLoader().getResources("io/swagger/v3/oas/annotations/media/Schema.class");
        var result = new ArrayList<URL>();
        while (resources.hasMoreElements()) {
            var connection = resources.nextElement().openConnection();
            if (connection instanceof JarURLConnection jar) result.add(jar.getJarFileURL());
        }
        assertEquals(2, result.size(), "Both annotation artifacts must remain visible for the collision probe");
        assertTrue(result.stream().anyMatch(u -> u.toString().contains("2.2.38")));
        assertTrue(result.stream().anyMatch(u -> u.toString().contains("3.0.0")));
        return result;
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void compileAndLoadCommonAnnotationsInBothArtifactOrders(boolean reverse) throws Exception {
        var jars = jars();
        jars.sort(java.util.Comparator.comparing(URL::toString));
        if (reverse) java.util.Collections.reverse(jars);
        var source = temporary.resolve("AnnotatedProbe.java");
        Files.writeString(source, """
                @io.swagger.v3.oas.annotations.security.SecurityRequirement(name="BearerAuth")
                public class AnnotatedProbe {
                    @io.swagger.v3.oas.annotations.media.Schema(description="common schema", nullable=true)
                    public String value;
                }
                """);
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Actual JDK compiler required");
        String classpath = String.join(java.io.File.pathSeparator,
                jars.stream().map(u -> { try { return Path.of(u.toURI()).toString(); } catch (Exception e) { throw new IllegalStateException(e); } }).toList());
        assertEquals(0, compiler.run(null, null, null, "-classpath", classpath, "-d", temporary.toString(), source.toString()));
        var urls = new ArrayList<URL>(); urls.add(temporary.toUri().toURL()); urls.addAll(jars);
        try (var loader = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader())) {
            var probe = loader.loadClass("AnnotatedProbe");
            var security = probe.getAnnotations()[0];
            assertEquals("BearerAuth", security.annotationType().getMethod("name").invoke(security));
            var schema = probe.getField("value").getAnnotations()[0];
            assertEquals("common schema", schema.annotationType().getMethod("description").invoke(schema));
            assertEquals(true, schema.annotationType().getMethod("nullable").invoke(schema));
            var receipt = new LinkedHashMap<String, Object>();
            receipt.put("status", "PASS"); receipt.put("javaVersion", System.getProperty("java.version"));
            receipt.put("order", jars.stream().map(URL::toString).toList());
            receipt.put("schemaOrigin", schema.annotationType().getProtectionDomain().getCodeSource().getLocation().toString());
            var nameDefault = security.annotationType().getMethod("name").getDefaultValue();
            receipt.put("securityNameDefault", nameDefault == null ? "<no-default>" : nameDefault);
            receipt.put("securityMethods", java.util.Arrays.stream(security.annotationType().getDeclaredMethods()).map(Object::toString).sorted().toList());
            Path out = Path.of("build/api01b/annotations"); Files.createDirectories(out);
            Files.writeString(out.resolve("order-" + reverse + ".json"), JsonMapper.builder().build().writeValueAsString(receipt));
        }
    }

    @Test
    void generationRuntimeLoadsExpectedAnnotationArtifactAndLedger() throws Exception {
        assertTrue(io.swagger.v3.oas.annotations.media.Schema.class.getProtectionDomain().getCodeSource()
                .getLocation().toString().contains("swagger-annotations-3.0.0.jar"));
        OpenApiContractMetadata.verifyUnappliedLedger();
    }
}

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
    @Test void privateHelperJvmBoundaryQualification() throws Exception {
        assertNull(System.getenv("LD_LIBRARY_PATH"),"Java worker must never inherit native loader search paths");
        assertNull(System.getenv("LD_PRELOAD"));
        if("true".equals(System.getenv("FM_TEST_HELPER_PREFLIGHT")))IsolatedDatabasePolicy.qualifyPrivateHelper();
    }
    @org.junit.jupiter.api.io.TempDir Path helperTemp;
    Map<String,String> helperFixture() throws Exception {
        // Windows may give JUnit an 8.3 alias for the user's temp directory.
        // Build this valid fixture with the real path expected by regularOwned.
        helperTemp = helperTemp.toRealPath();
        Path root=helperTemp.resolve("build/api01b/ci-toolchains/python");
        java.nio.file.Files.createDirectories(root.resolve("bin"));java.nio.file.Files.createDirectories(root.resolve("lib"));
        java.nio.file.Files.writeString(root.resolve("bin/python3.14"),"synthetic executable");java.nio.file.Files.writeString(root.resolve("lib/libpython3.14.so.1.0"),"synthetic library");
        return new java.util.HashMap<>(Map.of("FM_TEST_HELPER_MODE","PINNED_PRIVATE_V1","FM_TEST_HELPER_ROOT",root.toString(),"FM_TEST_HELPER_EXECUTABLE",root.resolve("bin/python3.14").toString(),"FM_TEST_HELPER_LIBRARY",root.resolve("lib/libpython3.14.so.1.0").toString(),"FM_TEST_HELPER_INVOCATION","123-1"));
    }
    IsolatedDatabasePolicy.Helper validateFixture(Map<String,String> values) throws Exception {
        Path root=helperTemp.resolve("build/api01b/ci-toolchains/python");
        return IsolatedDatabasePolicy.validateHelper(values,helperTemp,IsolatedDatabasePolicy.sha(root.resolve("bin/python3.14")),IsolatedDatabasePolicy.sha(root.resolve("lib/libpython3.14.so.1.0")));
    }
    @Test void helperModeAbsentPreservesLegacyAndPartialOrArbitraryMetadataRefuses() throws Exception {
        assertNull(IsolatedDatabasePolicy.validateHelper(Map.of(),helperTemp,"a","b"));
        var values=helperFixture();assertNotNull(validateFixture(values));
        for(String key:IsolatedDatabasePolicy.HELPER_KEYS) {
            var bad=new java.util.HashMap<>(values);bad.remove(key);
            assertEquals(IsolatedDatabasePolicy.Reason.HELPER_CONFIGURATION,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->validateFixture(bad)).reason);
        }
        for(String key:java.util.List.of("FM_TEST_HELPER_ROOT","FM_TEST_HELPER_EXECUTABLE","FM_TEST_HELPER_LIBRARY","FM_TEST_HELPER_INVOCATION")) {
            var bad=new java.util.HashMap<>(values);bad.put(key,"private-canary");
            assertThrows(IsolatedDatabasePolicy.Refusal.class,()->validateFixture(bad));
        }
    }
    @Test void privateHelperPinsRejectWrongExecutableAndLibrary() throws Exception {
        var values=helperFixture();Path root=helperTemp.resolve("build/api01b/ci-toolchains/python");
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_EXECUTABLE_IDENTITY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validateHelper(values,helperTemp,"0".repeat(64),IsolatedDatabasePolicy.sha(root.resolve("lib/libpython3.14.so.1.0")))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_LIBRARY_IDENTITY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validateHelper(values,helperTemp,IsolatedDatabasePolicy.sha(root.resolve("bin/python3.14")),"0".repeat(64))).reason);
    }
    @Test void helperOnlyEnvironmentRemovesAmbientLoaderAndServiceCanaries() throws Exception {
        var values=helperFixture();var helper=validateFixture(values);
        values.put("PATH","synthetic-path");values.put("LD_LIBRARY_PATH","private-canary:arbitrary");values.put("LD_PRELOAD","private-canary");values.put("DB_PASSWORD","private-canary");values.put("JAVA_TOOL_OPTIONS","private-canary");
        var filtered=IsolatedDatabasePolicy.helperEnvironment(values,helper,false);assertFalse(filtered.containsKey("LD_LIBRARY_PATH"));
        var corrected=IsolatedDatabasePolicy.helperEnvironment(values,helper,true);assertEquals(helper.library().getParent().toString(),corrected.get("LD_LIBRARY_PATH"));
        assertFalse(corrected.containsValue("private-canary"));assertFalse(corrected.containsKey("LD_PRELOAD"));assertFalse(corrected.containsKey("DB_PASSWORD"));assertFalse(corrected.containsKey("JAVA_TOOL_OPTIONS"));
    }
    @Test void helperRejectsRedirectedFileAndAncestorOnPosix() throws Exception {
        if(!java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix"))return;
        var values=helperFixture();Path file=Path.of(values.get("FM_TEST_HELPER_EXECUTABLE")),saved=file.resolveSibling("original");
        java.nio.file.Files.move(file,saved);java.nio.file.Files.createSymbolicLink(file,saved);
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_REDIRECTED,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->validateFixture(values)).reason);
        java.nio.file.Files.delete(file);java.nio.file.Files.move(saved,file);
        Path bin=file.getParent(),real=bin.resolveSibling("actual-bin");java.nio.file.Files.move(bin,real);java.nio.file.Files.createSymbolicLink(bin,real);
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_REDIRECTED,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->validateFixture(values)).reason);
    }
    @Test void manifestFailureCategoriesAreExactAndMessagesNeverAttachCanaries() throws Exception {
        var env=new java.util.HashMap<String,String>();
        assertEquals(IsolatedDatabasePolicy.Reason.MANIFEST_ENVIRONMENT,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.target(env)).reason);
        Path file=helperTemp.resolve("manifest.json");env.put("FM_TEST_MANIFEST",file.toString());env.put("FM_TEST_PASSWORD","a".repeat(64));
        java.nio.file.Files.writeString(file,"x".repeat(8193));assertEquals(IsolatedDatabasePolicy.Reason.MANIFEST_SIZE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.target(env)).reason);
        java.nio.file.Files.writeString(file,"invalid-private-canary");assertEquals(IsolatedDatabasePolicy.Reason.MANIFEST_PARSE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.target(env)).reason);
        java.nio.file.Files.writeString(file,"{}");assertEquals(IsolatedDatabasePolicy.Reason.MANIFEST_SCHEMA,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.target(env)).reason);
        java.nio.file.Files.writeString(file,"{\"version\":1}");assertEquals(IsolatedDatabasePolicy.Reason.MANIFEST_IDENTITY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.target(env)).reason);
        for(var reason:IsolatedDatabasePolicy.Reason.values()) {var error=IsolatedDatabasePolicy.denied(reason);assertEquals("CI-01: CI05_POLICY "+reason.name()+" EXIT -1",error.getMessage());assertNull(error.getCause());}
        assertEquals(IsolatedDatabasePolicy.Reason.UNKNOWN_INTERNAL,((IsolatedDatabasePolicy.Refusal)IsolatedDatabasePolicy.sanitized(new IllegalArgumentException("private-canary"))).reason);
    }
    @Test void effectivePolicyReasonsRetainFailClosedInspectionOrdering() {
        var env=safe();env.setActiveProfiles("development");assertEquals(IsolatedDatabasePolicy.Reason.ACTIVE_PROFILE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validate(env,target,()->fail("inspection must not execute"))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.DATASOURCE_EFFECTIVE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validate(safe().withProperty("spring.datasource.password","private-canary"),target,()->fail("inspection must not execute"))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.ALTERNATE_DATASOURCE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validate(safe().withProperty("spring.flyway.url","private-canary"),target,()->fail("inspection must not execute"))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.HIKARI_FLYWAY_OVERRIDE,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validate(safe().withProperty("spring.datasource.hikari.maximum-pool-size","private-canary"),target,()->fail("inspection must not execute"))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.DOCKER_INSPECTION_REFUSED,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.validate(safe(),target,()->{throw IsolatedDatabasePolicy.denied(IsolatedDatabasePolicy.Reason.DOCKER_INSPECTION_REFUSED);})).reason);
    }
    static final class StubProcess extends Process {
        boolean alive=true;final boolean timeout,interrupt;final String output;
        StubProcess(boolean timeout,boolean interrupt,String output){this.timeout=timeout;this.interrupt=interrupt;this.output=output;}
        @Override public java.io.OutputStream getOutputStream(){return java.io.OutputStream.nullOutputStream();}
        @Override public java.io.InputStream getInputStream(){return new java.io.ByteArrayInputStream(output.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        @Override public java.io.InputStream getErrorStream(){return java.io.InputStream.nullInputStream();}
        @Override public int waitFor(){return 1;}
        @Override public boolean waitFor(long t,java.util.concurrent.TimeUnit u) throws InterruptedException {if(interrupt)throw new InterruptedException();if(!timeout)alive=false;return !timeout;}
        @Override public int exitValue(){return 1;}
        @Override public boolean isAlive(){return alive;}
        @Override public void destroy(){alive=false;}
        @Override public Process destroyForcibly(){alive=false;return this;}
        @Override public java.util.stream.Stream<ProcessHandle> descendants(){return java.util.stream.Stream.empty();}
    }
    @Test void helperTimeoutInterruptionNonzeroLoaderAndOutputAreBoundedSyntheticOnly() {
        var timeout=new StubProcess(true,false,"");assertEquals(IsolatedDatabasePolicy.Reason.HELPER_TIMEOUT,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.collect(timeout,java.time.Duration.ofMillis(1))).reason);assertFalse(timeout.isAlive());
        try {assertEquals(IsolatedDatabasePolicy.Reason.HELPER_INTERRUPTED,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.collect(new StubProcess(false,true,""),java.time.Duration.ofMillis(1))).reason);assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_OUTPUT,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.collect(new StubProcess(false,false,"x".repeat(8193)),java.time.Duration.ofMillis(1))).reason);
        assertEquals(IsolatedDatabasePolicy.Reason.PYTHON_NATIVE_LOADER,IsolatedDatabasePolicy.childFailure(new IsolatedDatabasePolicy.Child(127,"","error while loading shared libraries: libpython3.14.so.1.0 private-canary")));
        assertEquals(IsolatedDatabasePolicy.Reason.HELPER_NONZERO,IsolatedDatabasePolicy.childFailure(new IsolatedDatabasePolicy.Child(1,"private-canary","private-canary")));
        assertEquals(IsolatedDatabasePolicy.Reason.DOCKER_INSPECTION_REFUSED,IsolatedDatabasePolicy.childFailure(new IsolatedDatabasePolicy.Child(2,"CI05_POLICY DOCKER_INSPECTION_REFUSED","")));
        assertEquals(IsolatedDatabasePolicy.Reason.PYTHON_STARTUP,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.execute(new ProcessBuilder(helperTemp.resolve("absent-python").toString()),java.time.Duration.ofMillis(1))).reason);
    }

    @Test void factoryRefusalReasonsExecuteBeforeAnyBeanConstruction() {
        var f=new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        assertEquals(IsolatedDatabasePolicy.Reason.DATASOURCE_COUNT,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabaseContextCustomizerFactory.requireApprovedFactories(f,new String[]{"unexpected"},new String[0])).reason);
        var ds=new org.springframework.beans.factory.support.RootBeanDefinition(Object.class);ds.setFactoryBeanName("unapproved");f.registerBeanDefinition("dataSource",ds);
        assertEquals(IsolatedDatabasePolicy.Reason.DATASOURCE_FACTORY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabaseContextCustomizerFactory.requireApprovedFactories(f,new String[]{"dataSource"},new String[0])).reason);
        ds.setFactoryBeanName("org.springframework.boot.jdbc.autoconfigure.DataSourceConfiguration$Hikari");
        var fly=new org.springframework.beans.factory.support.RootBeanDefinition(Object.class);fly.setFactoryBeanName("unapproved");f.registerBeanDefinition("flyway",fly);
        assertEquals(IsolatedDatabasePolicy.Reason.FLYWAY_FACTORY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabaseContextCustomizerFactory.requireApprovedFactories(f,new String[]{"dataSource"},new String[]{"flyway"})).reason);
        // Model only the type-name inventory; no unsupported factory or bean is instantiated.
        var detailFactory=new org.springframework.beans.factory.support.DefaultListableBeanFactory() {
            @Override public String[] getBeanNamesForType(Class<?> type,boolean includeNonSingletons,boolean allowEagerInit){return new String[]{"details"};}
        };
        var detail=new org.springframework.beans.factory.support.RootBeanDefinition(Object.class);detail.setFactoryBeanName("unapproved");detailFactory.registerBeanDefinition("details",detail);
        assertEquals(IsolatedDatabasePolicy.Reason.CONNECTION_DETAILS_FACTORY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabaseContextCustomizerFactory.requireDefaultFactory(detailFactory,String.class,"approved")).reason);
        var custom=new org.springframework.beans.factory.support.DefaultListableBeanFactory();custom.registerBeanDefinition("unsafeCustomizer",new org.springframework.beans.factory.support.RootBeanDefinition(ConnectionChangingCustomizer.class));
        assertEquals(IsolatedDatabasePolicy.Reason.FLYWAY_CUSTOMIZER,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabaseContextCustomizerFactory.requireSafeFlywayCustomizers(custom)).reason);
    }
    @Test void helperRuntimePayloadIdentityMismatchAndMissingObservationRefuse() {
        var helper=new IsolatedDatabasePolicy.Helper(Path.of("synthetic"),Path.of("synthetic-library"),"123-1");
        for(String text:java.util.List.of("invalid-private-canary","{}","{\"status\":\"PASS\",\"version\":\"system-python\"}")) {
            assertEquals(IsolatedDatabasePolicy.Reason.PYTHON_RUNTIME_IDENTITY,assertThrows(IsolatedDatabasePolicy.Refusal.class,()->IsolatedDatabasePolicy.requireProbe(new IsolatedDatabasePolicy.Child(0,text,""),helper)).reason);
        }
    }
}

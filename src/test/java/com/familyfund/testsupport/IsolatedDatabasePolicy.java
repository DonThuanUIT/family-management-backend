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

    public static IllegalStateException denied() {return denied(Reason.UNKNOWN_INTERNAL);}

    public enum Reason {
        UNKNOWN_INTERNAL, MANIFEST_ENVIRONMENT, MANIFEST_SIZE, MANIFEST_PARSE, MANIFEST_SCHEMA, MANIFEST_IDENTITY,
        ACTIVE_PROFILE, DATASOURCE_EFFECTIVE, ALTERNATE_DATASOURCE, HIKARI_FLYWAY_OVERRIDE,
        DATASOURCE_COUNT, DATASOURCE_FACTORY, FLYWAY_FACTORY, CONNECTION_DETAILS_FACTORY, FLYWAY_CUSTOMIZER,
        HELPER_CONFIGURATION, HELPER_REDIRECTED, HELPER_EXECUTABLE_IDENTITY, HELPER_LIBRARY_IDENTITY,
        PYTHON_EXECUTABLE_RESOLUTION, PYTHON_STARTUP, PYTHON_NATIVE_LOADER, PYTHON_RUNTIME_IDENTITY,
        HELPER_LOADER_CONFIG, HELPER_TIMEOUT, HELPER_INTERRUPTED, HELPER_NONZERO, HELPER_OUTPUT,
        DOCKER_INSPECTION_REFUSED, WIRE_FACTORY_BIND, WIRE_CONNECTOR_BIND
    }
    public static final class Refusal extends IllegalStateException {
        final Reason reason; final int exit;
        Refusal(Reason reason,int exit) {super("CI-01: CI05_POLICY "+reason.name()+" EXIT "+exit);this.reason=reason;this.exit=exit;}
    }
    public static Refusal denied(Reason reason) {return new Refusal(reason,-1);}
    public static Refusal denied(Reason reason,int exit) {return new Refusal(reason,exit);}
    static RuntimeException sanitized(Exception error) {return error instanceof Refusal r?r:denied(Reason.UNKNOWN_INTERNAL);}
    static final String PYTHON_SHA="a5230d8adbd26c2185d77fb003597c4ee9c44c2369fc179122ff7c3a3a58ae59";
    static final String LIBRARY_SHA="ce19367f84f6a9f096c0ccd2047aba8197101e5637e065471235aed8df7cbb3c";
    static final Set<String> HELPER_KEYS=Set.of("FM_TEST_HELPER_MODE","FM_TEST_HELPER_ROOT","FM_TEST_HELPER_EXECUTABLE","FM_TEST_HELPER_LIBRARY","FM_TEST_HELPER_INVOCATION");
    record Helper(Path executable,Path library,String invocation) { }
    static String sha(Path path) throws Exception {
        var digest=java.security.MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(path)) {byte[] b=new byte[65536];for(int n;(n=in.read(b))>=0;)digest.update(b,0,n);}
        return java.util.HexFormat.of().formatHex(digest.digest());
    }
    static void regularOwned(Path file,Path root) throws Exception {
        if(!file.isAbsolute()||!file.normalize().equals(file)||!file.startsWith(root)||!file.toRealPath().equals(file))throw denied(Reason.HELPER_REDIRECTED);
        for(Path p=file;p!=null;p=p.getParent()) {
            var a=Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS);
            if(a.isSymbolicLink()||a.isOther())throw denied(Reason.HELPER_REDIRECTED);
        }
        if(!Files.isRegularFile(file,java.nio.file.LinkOption.NOFOLLOW_LINKS))throw denied(Reason.HELPER_REDIRECTED);
        if(file.getFileSystem().supportedFileAttributeViews().contains("unix")&&((Number)Files.getAttribute(file,"unix:nlink",java.nio.file.LinkOption.NOFOLLOW_LINKS)).longValue()!=1)throw denied(Reason.HELPER_REDIRECTED);
    }
    // The injectable expected hashes are a package-private DB-free test seam; real callers use pinned constants below.
    static Helper validateHelper(Map<String,String> env,Path workspace,String executableHash,String libraryHash) {
        if(HELPER_KEYS.stream().noneMatch(env::containsKey))return null;
        try {
            if(!HELPER_KEYS.stream().allMatch(env::containsKey)||!"PINNED_PRIVATE_V1".equals(env.get("FM_TEST_HELPER_MODE"))||!env.get("FM_TEST_HELPER_INVOCATION").matches("[1-9][0-9]{0,19}-[1-9][0-9]{0,5}"))throw denied(Reason.HELPER_CONFIGURATION);
            Path root=workspace.toAbsolutePath().normalize().resolve("build/api01b/ci-toolchains/python");
            if(!root.toString().equals(env.get("FM_TEST_HELPER_ROOT")))throw denied(Reason.HELPER_CONFIGURATION);
            Path exe=Path.of(env.get("FM_TEST_HELPER_EXECUTABLE")),lib=Path.of(env.get("FM_TEST_HELPER_LIBRARY"));
            if(!exe.equals(root.resolve("bin/python3.14"))||!lib.equals(root.resolve("lib/libpython3.14.so.1.0")))throw denied(Reason.HELPER_CONFIGURATION);
            regularOwned(exe,root);regularOwned(lib,root);
            if(!sha(exe).equals(executableHash))throw denied(Reason.HELPER_EXECUTABLE_IDENTITY);
            if(!sha(lib).equals(libraryHash))throw denied(Reason.HELPER_LIBRARY_IDENTITY);
            return new Helper(exe,lib,env.get("FM_TEST_HELPER_INVOCATION"));
        }catch(Refusal error){throw error;}catch(Exception ignored){throw denied(Reason.HELPER_REDIRECTED);}
    }
    static Helper privateHelper() {return validateHelper(System.getenv(),Path.of(System.getProperty("user.dir")),PYTHON_SHA,LIBRARY_SHA);}
    static Map<String,String> helperEnvironment(Map<String,String> current,Helper helper,boolean loader) {
        var result=new java.util.HashMap<String,String>();
        var allowed=Set.of("PATH","SYSTEMROOT","WINDIR","HOME","USERPROFILE","TEMP","TMP","TMPDIR","LANG","LC_ALL","FM_TEST_MANIFEST","FM_TEST_PASSWORD","FM_TEST_DOCKER");
        current.forEach((k,v)->{if(allowed.contains(k.toUpperCase())||HELPER_KEYS.contains(k))result.put(k,v);});
        if(loader)result.put("LD_LIBRARY_PATH",helper.library().getParent().toString());
        return result;
    }
    record Child(int exit,String out,String err) { }
    static String boundedRead(java.io.InputStream in) {
        try(in) {return new String(in.readNBytes(8193),java.nio.charset.StandardCharsets.UTF_8);}
        catch(java.io.IOException ignored){throw denied(Reason.HELPER_OUTPUT);}
    }
    static Child execute(ProcessBuilder builder,Duration timeout) {
        Process process;
        try {process=builder.start();}catch(java.io.IOException ignored){throw denied(Reason.PYTHON_STARTUP);}
        return collect(process,timeout);
    }
    static Child collect(Process process,Duration timeout) {
        var out=java.util.concurrent.CompletableFuture.supplyAsync(()->boundedRead(process.getInputStream()));
        var err=java.util.concurrent.CompletableFuture.supplyAsync(()->boundedRead(process.getErrorStream()));
        try {
            if(!process.waitFor(timeout.toMillis(),TimeUnit.MILLISECONDS))throw denied(Reason.HELPER_TIMEOUT);
            var result=new Child(process.exitValue(),out.get(5,TimeUnit.SECONDS),err.get(5,TimeUnit.SECONDS));
            if(result.out().length()>8192||result.err().length()>8192)throw denied(Reason.HELPER_OUTPUT,result.exit());
            return result;
        }catch(InterruptedException ignored){Thread.currentThread().interrupt();throw denied(Reason.HELPER_INTERRUPTED);}
        catch(Refusal error){throw error;}catch(Exception ignored){throw denied(Reason.HELPER_OUTPUT);}
        finally {if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}}
    }
    static Reason childFailure(Child child) {
        if(child.err().contains("error while loading shared libraries:")&&child.err().contains("libpython3.14.so.1.0"))return Reason.PYTHON_NATIVE_LOADER;
        var matcher=java.util.regex.Pattern.compile("(?m)^CI05_POLICY ([A-Z_]+)$").matcher(child.out()+"\n"+child.err());
        if(matcher.find())try{return Reason.valueOf(matcher.group(1));}catch(IllegalArgumentException ignored) { }
        return Reason.HELPER_NONZERO;
    }
    static ProcessBuilder helperBuilder(Helper helper,boolean loader,String...args) {
        if(!helper.equals(privateHelper()))throw denied(Reason.HELPER_CONFIGURATION);
        var command=new java.util.ArrayList<String>();command.add(helper.executable().toString());command.add("-B");command.add("scripts/test-db.py");command.addAll(java.util.List.of(args));
        var builder=new ProcessBuilder(command);builder.environment().clear();builder.environment().putAll(helperEnvironment(System.getenv(),helper,loader));return builder;
    }
    static Child helperProbe(Helper helper,boolean loader) {
        Child result=execute(helperBuilder(helper,loader,"helper-probe"),Duration.ofSeconds(45));
        requireProbe(result,helper);return result;
    }
    static void requireProbe(Child result,Helper helper) {
        if(result.exit()!=0)throw denied(childFailure(result),result.exit());
        try {
            var value=JsonMapper.builder().build().readTree(result.out().strip());
            if(value.size()!=6||!"PASS".equals(value.path("status").asText())||!"3.14.8".equals(value.path("version").asText())||!PYTHON_SHA.equals(value.path("executableSha256").asText())||!LIBRARY_SHA.equals(value.path("librarySha256").asText())||!helper.invocation().equals(value.path("invocation").asText())||!"PASS".equals(value.path("dockerPolicy").asText()))throw denied(Reason.PYTHON_RUNTIME_IDENTITY,result.exit());
        }catch(Refusal error){throw error;}catch(Exception ignored){throw denied(Reason.PYTHON_RUNTIME_IDENTITY,result.exit());}
    }
    static Map<String,Object> probeObservation(Helper helper,boolean loader) {
        try {var child=helperProbe(helper,loader);return Map.of("state","PASS","reason","VERIFIED","exit",child.exit());}
        catch(Refusal error){return Map.of("state","FAIL","reason",error.reason.name(),"exit",error.exit);}
    }
    public static void qualifyPrivateHelper() throws Exception {
        var helper=privateHelper();if(helper==null)throw denied(Reason.HELPER_CONFIGURATION);
        var comparisons=new java.util.LinkedHashMap<String,Object>();
        comparisons.put("A_APPROVED",probeObservation(helper,true));
        comparisons.put("B_FILTERED",probeObservation(helper,false));
        comparisons.put("C_CORRECTED",probeObservation(helper,true));
        var value=Map.of("schema",1,"invocation",helper.invocation(),"executableSha256",PYTHON_SHA,"librarySha256",LIBRARY_SHA,"version","3.14.8","comparisons",comparisons);
        Path root=Path.of("build/api01b/ci-hosted").toAbsolutePath().normalize();Files.createDirectories(root);
        for(Path p=root;p!=null;p=p.getParent())if(Files.isSymbolicLink(p)||Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,java.nio.file.LinkOption.NOFOLLOW_LINKS).isOther())throw denied(Reason.HELPER_REDIRECTED);
        Files.writeString(root.resolve("jvm-helper-preflight.json"),JsonMapper.builder().build().writeValueAsString(value),java.nio.file.StandardOpenOption.CREATE_NEW);
        if(!"PASS".equals(((Map<?,?>)comparisons.get("A_APPROVED")).get("state"))||!"PASS".equals(((Map<?,?>)comparisons.get("C_CORRECTED")).get("state")))throw denied(Reason.PYTHON_RUNTIME_IDENTITY);
    }

    public static Target target(Map<String, String> environment) {
        try {
            String file = environment.get("FM_TEST_MANIFEST");
            String password = environment.getOrDefault("FM_TEST_PASSWORD", "");
            if (file == null || !password.matches("[0-9a-f]{64}")) throw denied(Reason.MANIFEST_ENVIRONMENT);
            Path path = Path.of(file).toAbsolutePath();
            try {if(Files.size(path)>8192)throw denied(Reason.MANIFEST_SIZE);}
            catch(Refusal error){throw error;}catch(Exception ignored){throw denied(Reason.MANIFEST_SIZE);}
            JsonNode data;
            try {data=JsonMapper.builder().build().readTree(Files.readString(path));}
            catch(Exception ignored){throw denied(Reason.MANIFEST_PARSE);}
            if(data==null||!data.isObject()||!data.path("version").isInt()||data.path("version").asInt()!=1)throw denied(Reason.MANIFEST_SCHEMA);
            String host = data.path("host").asText();
            String database = data.path("database").asText();
            String user = data.path("username").asText();
            int port = data.path("port").asInt();
            if (data.path("version").asInt() != 1 || !host.equals("127.0.0.1")
                    || port < 1024 || port > 65535 || !database.matches("fmtest_[a-z0-9_]{8,40}")
                    || !user.equals("fmtest") || !data.path("runId").asText().matches("[a-z0-9][a-z0-9_-]{7,47}")
                    || !data.path("containerId").asText().matches("[0-9a-f]{64}")
                    || !data.path("imageId").asText().matches("sha256:[0-9a-f]{64}")) throw denied(Reason.MANIFEST_IDENTITY);
            return new Target(path, "jdbc:postgresql://127.0.0.1:" + port + "/" + database, user, password);
        } catch (Exception ignored) {
            throw sanitized(ignored);
        }
    }

    public static void validate(ConfigurableEnvironment env, Target target, Runnable inspectDocker) {
        try {
            if (!Set.of(env.getActiveProfiles()).equals(Set.of("isolated-test"))) throw denied(Reason.ACTIVE_PROFILE);
            if (!target.url().equals(env.getProperty("spring.datasource.url"))
                    || !target.username().equals(env.getProperty("spring.datasource.username"))
                    || !target.password().equals(env.getProperty("spring.datasource.password"))
                    || !"org.postgresql.Driver".equals(env.getProperty("spring.datasource.driver-class-name"))) throw denied(Reason.DATASOURCE_EFFECTIVE);
            // Reject alternate connection routes instead of letting their precedence bypass the policy.
            for (String key : new String[]{"spring.datasource.jndi-name", "spring.datasource.type",
                    "spring.datasource.hikari.jdbc-url", "spring.datasource.hikari.data-source-class-name",
                    "spring.datasource.hikari.data-source-j-n-d-i", "spring.flyway.url", "spring.flyway.user",
                    "spring.flyway.password", "spring.config.import", "spring.config.location",
                    "spring.config.additional-location", "spring.jpa.properties.jakarta.persistence.jdbc.url",
                    "spring.jpa.properties.javax.persistence.jdbc.url", "spring.jpa.properties.hibernate.connection.url",
                    "spring.jpa.properties.hibernate.connection.datasource"}) {
                if (env.containsProperty(key)) throw denied(Reason.ALTERNATE_DATASOURCE);
            }
            // Hikari's nested data-source-properties could override the underlying driver's host/user.
            for (var source : env.getPropertySources()) {
                if (source instanceof org.springframework.core.env.EnumerablePropertySource<?> enumerable) {
                    for (String name : enumerable.getPropertyNames()) {
                        String normalized = name.toLowerCase().replace('_', '.').replace("-", "");
                        if (normalized.startsWith("spring.datasource.hikari.")
                                || normalized.startsWith("spring.flyway.jdbcproperties")
                                || normalized.startsWith("spring.jpa.properties.hibernate.connection.")) throw denied(Reason.HIKARI_FLYWAY_OVERRIDE);
                    }
                }
            }
            inspectDocker.run();
        } catch (Exception ignored) {
            throw sanitized(ignored);
        }
    }

    public static void inspectDocker(Target target) {
        Helper helper=privateHelper();
        ProcessBuilder builder;
        if(helper!=null) {
            helperProbe(helper,true); // Real pinned identity and Docker endpoint preflight; never bypass inspection.
            builder=helperBuilder(helper,true,"check","--manifest",target.manifest().toString());
        } else {
            String python=System.getProperty("os.name").startsWith("Windows")?"python.exe":"python3";
            String path=System.getenv().getOrDefault("PATH","");
            boolean found=java.util.Arrays.stream(path.split(java.util.regex.Pattern.quote(java.io.File.pathSeparator))).filter(x->!x.isBlank()).anyMatch(x->Files.isRegularFile(Path.of(x).resolve(python)));
            if(!found)throw denied(Reason.PYTHON_EXECUTABLE_RESOLUTION);
            builder=new ProcessBuilder(python,"-B","scripts/test-db.py","check","--manifest",target.manifest().toString());
        }
        Child child=execute(builder,Duration.ofSeconds(45));
        if(child.exit()!=0)throw denied(childFailure(child),child.exit());
    }
}

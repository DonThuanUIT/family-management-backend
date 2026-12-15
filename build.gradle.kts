plugins {
    java
    jacoco
    id("org.springframework.boot") version "4.1.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "com.familyfund"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

repositories {
    mavenCentral()
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.ai:spring-ai-bom:2.0.1")
        mavenBom("org.springframework.modulith:spring-modulith-bom:2.1.1")
    }
}

dependencies {
    // Spring Boot Starters
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.aspectj:aspectjweaver:1.9.25.1")
    // US-49: generate electronic receipts in PDF format
    implementation("com.github.librepdf:openpdf:2.0.3")
    // US-32: parse PDFs before accepting private family documents.
    implementation("org.apache.pdfbox:pdfbox:3.0.8")
    // US-31: parse and generate Excel (.xlsx) and CSV files for bulk member import.
    implementation("org.apache.poi:poi-ooxml:5.4.0")
    implementation("org.apache.commons:commons-csv:1.13.0")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    testImplementation("org.springframework.boot:spring-boot-starter-test")

    // JWT (io.jsonwebtoken)
    implementation("io.jsonwebtoken:jjwt-api:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-impl:0.12.6")
    runtimeOnly("io.jsonwebtoken:jjwt-jackson:0.12.6")

    // Spring Modulith
    implementation("org.springframework.modulith:spring-modulith-starter-core")
    testImplementation("org.springframework.modulith:spring-modulith-starter-test")

    // Spring AI
    implementation("org.springframework.ai:spring-ai-starter-vector-store-pgvector")

    // Database Driver & Migration
    runtimeOnly("org.postgresql:postgresql")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.flywaydb:flyway-core")
    runtimeOnly("org.flywaydb:flyway-database-postgresql")

    // MapStruct
    implementation("org.mapstruct:mapstruct:1.6.3")
    annotationProcessor("org.mapstruct:mapstruct-processor:1.6.3")
    testAnnotationProcessor("org.mapstruct:mapstruct-processor:1.6.3")

    // Lombok
    compileOnly("org.projectlombok:lombok")
    annotationProcessor("org.projectlombok:lombok")
    testCompileOnly("org.projectlombok:lombok")
    testAnnotationProcessor("org.projectlombok:lombok")

    // Lombok MapStruct Binding
    annotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")
    testAnnotationProcessor("org.projectlombok:lombok-mapstruct-binding:0.2.0")

    // Test Dependencies
    testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.junit.platform:junit-platform-launcher")
}

jacoco { toolVersion = "0.8.14" }
val ciSuite = providers.gradleProperty("ciSuite").orElse("all").get()
require(ciSuite in setOf("all", "unit", "integration", "migration", "smoke")) {
    "Unsupported offline ciSuite: $ciSuite (external live execution requires separate authorization)"
}

fun loadDotEnv(): Map<String, String> {
    val envMap = mutableMapOf<String, String>()
    val envFile = file(".env")
    if (envFile.exists()) {
        envFile.readLines().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#") && trimmed.contains("=")) {
                val parts = trimmed.split("=", limit = 2)
                envMap[parts[0].trim()] = parts[1].trim()
            }
        }
    }
    return envMap
}

tasks.withType<org.springframework.boot.gradle.tasks.run.BootRun> {
    environment(loadDotEnv())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform {
        if (name == "test" && ciSuite != "all") includeTags(ciSuite)
        else excludeTags("external")
    }
    // Each disposable run must execute against its own database; never reuse a past test result.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    // Never import development .env or ambient service credentials into a test JVM.
    doFirst {
        val osKeys = setOf("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR",
            "HOME", "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL")
        val testKeys = setOf("FM_TEST_MANIFEST", "FM_TEST_PASSWORD", "FM_TEST_DOCKER",
            "FM_TEST_HELPER_MODE", "FM_TEST_HELPER_ROOT", "FM_TEST_HELPER_EXECUTABLE", "FM_TEST_HELPER_LIBRARY",
            "FM_TEST_HELPER_INVOCATION", "FM_TEST_HELPER_PREFLIGHT")
        setEnvironment(System.getenv().filterKeys { it.uppercase() in osKeys || it in testKeys })
    }
    systemProperty("spring.profiles.active", "isolated-test")
    // The JDBC driver sends the JVM's default zone as the connection's TimeZone. On a Windows host that is often
    // the legacy alias "Asia/Saigon"; PostgreSQL 16.16 ships a tzdata where that alias is no longer a valid zone
    // name, so every Spring context dies with "invalid value for parameter TimeZone". Pin the test JVM to the
    // canonical zone so the suite does not depend on the host's tz database.
    systemProperty("user.timezone", "Asia/Ho_Chi_Minh")
    extensions.configure<JacocoTaskExtension> {
        destinationFile = layout.buildDirectory.file("jacoco/$name-$ciSuite.exec").get().asFile
    }
}

tasks.named<Test>("test") {
    failOnNoDiscoveredTests = true
    filter.setFailOnNoMatchingTests(true)
    val reportGroup = if (ciSuite == "all") "test" else ciSuite
    reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/$reportGroup"))
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/$reportGroup"))
    finalizedBy("jacocoTestReport")
    if (ciSuite == "integration") {
        maxParallelForks = 1
        // Bound cached Boot contexts/pools without forking JVMs for tag-excluded candidates.
        systemProperty("spring.test.context.cache.maxSize", "2")
    }
}

tasks.named<JacocoReport>("jacocoTestReport") {
    executionData.setFrom(layout.buildDirectory.file("jacoco/test-$ciSuite.exec"))
    reports {
        html.required.set(true)
        xml.required.set(true)
        html.outputLocation.set(layout.buildDirectory.dir("reports/jacoco/$ciSuite/html"))
        xml.outputLocation.set(layout.buildDirectory.file("reports/jacoco/$ciSuite/coverage.xml"))
    }
}

tasks.register<JavaExec>("verifyTestInventory") {
    description = "Verify effective primary tags and complete, disjoint actual JUnit suite routes"
    group = "verification"
    dependsOn(tasks.testClasses)
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass.set("com.familyfund.testsupport.CiTestInventory")
    doFirst {
        val osKeys = setOf("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR",
            "HOME", "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL")
        setEnvironment(System.getenv().filterKeys { it.uppercase() in osKeys })
    }
}

// A deliberately small DB-free safety suite; full classification belongs to CI-02.
tasks.register<Test>("testSafetyTest") {
    description = "Verify database safety without Docker or database access"
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    filter {
        includeTestsMatching("com.familyfund.testsupport.IsolatedDatabasePolicyTest")
        includeTestsMatching("com.familyfund.testsupport.IsolatedDatabaseBootstrapSafetyTest")
    }
}

// API-01A: documentation tooling is never part of main or ordinary test classpaths.
val openapi by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output
    runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output
}
configurations[openapi.implementationConfigurationName].extendsFrom(configurations.testImplementation.get())
configurations[openapi.runtimeOnlyConfigurationName].extendsFrom(configurations.testRuntimeOnly.get())
dependencies {
    add(openapi.implementationConfigurationName, "org.springdoc:springdoc-openapi-starter-webmvc-api:3.2.1")
}

fun registerOpenApiTest(name: String, testClass: String, reportGroup: String) = tasks.register<Test>(name) {
    group = "verification"
    dependsOn(tasks.testClasses, tasks.named(openapi.classesTaskName))
    testClassesDirs = openapi.output.classesDirs
    // Test resources precede production resources, preserving accepted CI-01 overrides.
    classpath = files(openapi.output, sourceSets.test.get().output, sourceSets.main.get().output,
        configurations[openapi.runtimeClasspathConfigurationName])
    filter.includeTestsMatching(testClass)
    filter.setFailOnNoMatchingTests(true)
    failOnNoDiscoveredTests = true
    maxParallelForks = 1
    reports.junitXml.outputLocation.set(layout.buildDirectory.dir("test-results/$reportGroup"))
    reports.html.outputLocation.set(layout.buildDirectory.dir("reports/tests/$reportGroup"))
    doFirst {
        val childClasspath = layout.buildDirectory.file("api01/child-classpath.txt").get().asFile
        childClasspath.parentFile.mkdirs()
        childClasspath.writeText(classpath.asPath)
        systemProperty("api01.child.classpathFile", childClasspath.absolutePath)
    }
}
registerOpenApiTest("openApiGenerationTest", "com.familyfund.openapi.OpenApiGenerationTest", "openapi")
registerOpenApiTest("openApiGenerationSafetyTest", "com.familyfund.openapi.OpenApiGenerationSafetyTest", "openapi-safety")
registerOpenApiTest("openApiAnnotationCompatibilityTest", "com.familyfund.openapi.OpenApiAnnotationCompatibilityTest", "openapi-annotations")
registerOpenApiTest("openApiContractParityTest", "com.familyfund.openapi.OpenApiContractParityTest", "openapi-contract")

// R4: fixed isolated true-wire class; generation and existing parity contexts stay MOCK.
registerOpenApiTest("openApiSettlementWireTest", "com.familyfund.openapi.OpenApiSettlementWireTest", "openapi-settlement-wire")
tasks.named<Test>("openApiGenerationSafetyTest") {
    filter.includeTestsMatching("com.familyfund.openapi.OpenApiSettlementWireSafetyTest")
}

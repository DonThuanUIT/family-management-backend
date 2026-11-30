plugins {
    java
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
    useJUnitPlatform()
    // Each disposable run must execute against its own database; never reuse a past test result.
    outputs.upToDateWhen { false }
    outputs.cacheIf { false }
    // Never import development .env or ambient service credentials into a test JVM.
    doFirst {
        val osKeys = setOf("PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR",
            "HOME", "USERPROFILE", "JAVA_HOME", "GRADLE_USER_HOME", "LANG", "LC_ALL")
        val testKeys = setOf("FM_TEST_MANIFEST", "FM_TEST_PASSWORD", "FM_TEST_DOCKER")
        setEnvironment(System.getenv().filterKeys { it.uppercase() in osKeys || it in testKeys })
    }
    systemProperty("spring.profiles.active", "isolated-test")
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

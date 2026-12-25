import com.google.protobuf.gradle.*

plugins {
    alias(libs.plugins.protobuf)
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
    // Shiina core: sandbox path contract tests live in testFixtures.
    // No testFixtures sources are copied in this change (core/src/test* is
    // owned by another task); the plugin is kept so that source set can be
    // added later without build-script changes.
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

ktlint {
    // P474: report-only on adoption (2026-12-25). The tree predates the gate;
    // failures are tracked in ci/ktlint-baseline.xml and flipped to hard
    // failures in a follow-up once the baseline drains. Version pinned in
    // the catalog (libs.versions ktlint) and editorconfig in ../.editorconfig.
    ignoreFailures.set(true)
    android.set(false)
    version.set(libs.versions.ktlint.get())
    baseline.set(rootProject.file("ci/ktlint-baseline.xml"))
    filter {
        exclude("**/build/**")
        exclude("**/src/main/proto/**")
    }
}

// Shiina core (run/trace code uses io.opentelemetry.proto.*
// generated classes): extract the OTel trace .proto files shipped in the
// opentelemetry-proto jar and generate Java-lite sources from them.
val traceSchemas by configurations.creating { isTransitive = false }
val extractTraceSchemas by tasks.registering(Sync::class) {
    from({ zipTree(traceSchemas.singleFile) }) {
        include("opentelemetry/proto/common/v1/common.proto", "opentelemetry/proto/resource/v1/resource.proto",
            "opentelemetry/proto/trace/v1/trace.proto", "opentelemetry/proto/collector/trace/v1/trace_service.proto")
    }
    into(layout.buildDirectory.dir("trace-schemas"))
}
sourceSets.main { proto.srcDir(extractTraceSchemas) }
protobuf {
    protoc { artifact = "com.google.protobuf:protoc:${libs.versions.protobuf.get()}" }
    generateProtoTasks {
        all().configureEach { builtins { named("java") { option("lite") } } }
    }
}

dependencies {
    implementation(libs.protobuf.lite)
    traceSchemas(libs.otel.proto)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.commons.compress)
    // Parsing SKILL.md YAML headers when importing skills (Shiina core dep).
    implementation(libs.snakeyaml.engine)
    // web_fetch converts HTML to readable text (Shiina core dep).
    implementation(libs.jsoup)
    testImplementation(libs.junit)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    // Shiina core test deps (TLS in tests; sqlite-jdbc stands in for Android SQLite on JVM).
    testImplementation(libs.conscrypt.openjdk.uber)
    testImplementation(libs.sqlite.jdbc)
    // The memory store's JDBC driver seam: JVM/tests only (the :app ships
    // the same store over Android's framework SQLite, no driver needed).
    testFixturesImplementation(libs.junit)
    testFixturesImplementation(libs.sqlite.jdbc)
    testFixturesImplementation(libs.kotlinx.serialization.json)
}

// Shiina core: at build time scan knowledge/apps, knowledge/sites
// and skills headers, validate them, and generate knowledge/index.json as a
// resource (runtime cannot list resource directories). Package renamed
// com.example.shiina -> com.example.shiina; logic unchanged.
// Deliberately NOT Shiina core/build.gradle.kts: updateReadme,
// chatgptCheck source set/task, repoTest, relayGatewayBinary/relayTest and
// cliContractTest/cliTest tasks (they read Shiina repo files outside :core).
val knowledgeIndex by tasks.registering(JavaExec::class) {
    val resources = file("src/main/resources")
    val out = layout.buildDirectory.dir("generated/knowledge-index")
    inputs.dir(resources.resolve("knowledge")).withPropertyName("knowledge")
    inputs.dir(resources.resolve("skills")).withPropertyName("skills")
    outputs.dir(out)
    classpath = sourceSets.main.get().output.classesDirs + configurations.runtimeClasspath.get()
    mainClass.set("com.example.shiina.core.learn.knowledge.KnowledgeIndex")
    argumentProviders.add(CommandLineArgumentProvider {
        listOf(resources.absolutePath, out.get().file("knowledge/index.json").asFile.absolutePath)
    })
}
sourceSets.main { resources.srcDir(knowledgeIndex) }

// Golden/snapshot regeneration: -PupdateSnapshots switches PromptSurface/LoopSnapshot
// to write mode (shiina.updateSnapshots system property) and SystemPromptAssemblyTest
// to write mode (UPDATE_GOLDEN=1 env). Without this wiring the documented flag did nothing.
tasks.withType<Test> {
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStackTraces = false
    }
    if (project.hasProperty("updateSnapshots")) {
        systemProperty("shiina.updateSnapshots", "true")
        environment("UPDATE_GOLDEN", "1")
    }
}

package com.example.shiina.settings

/**
 * The licence list behind Settings › About › Licenses.
 *
 * Source of truth, read 2026-12-16 — nothing is listed here that the build files do
 * not really declare:
 *  - `gradle/libs.versions.toml` — coordinates and versions.
 *  - `app/build.gradle.kts` — `androidx.core:core-ktx`, `androidx.activity:activity-compose`,
 *    the Compose BOM with `androidx.compose.ui:ui`, `androidx.compose.ui:ui-graphics`,
 *    `androidx.compose.material3:material3`, `androidx.compose.material:material-icons-core`,
 *    `androidx.compose.ui:ui-tooling-preview` (debug only), `org.jetbrains.kotlinx:kotlinx-coroutines-android`,
 *    `org.jetbrains.kotlinx:kotlinx-serialization-json`, `com.squareup.okhttp3:okhttp`,
 *    `com.google.protobuf:protobuf-javalite`, `io.opentelemetry.proto:opentelemetry-proto`
 *    (declared by `:app` for OTLP export; `:core` extracts its schemas at build time),
 *    `dev.rikka.shizuku:api` + `dev.rikka.shizuku:provider`,
 *    `org.tukaani:xz` and the bundled `app/libs/sherpa-onnx-2.0.3-static.aar`
 *    (IMP-044 — rows below carry the detail),
 *    and for tests `junit:junit` + `org.json:json`.
 *  - `core/build.gradle.kts` — `com.google.protobuf:protobuf-javalite`,
 *    `io.opentelemetry.proto:opentelemetry-proto` (schemas extracted at build time),
 *    `com.squareup.okhttp3:okhttp`, `org.jetbrains.kotlinx:kotlinx-serialization-json`,
 *    `org.jetbrains.kotlinx:kotlinx-coroutines-core`, `org.apache.commons:commons-compress`,
 *    `org.snakeyaml:snakeyaml-engine`, `org.jsoup:jsoup`, plus the test/testFixtures
 *    dependencies `junit:junit`, `com.squareup.okhttp3:mockwebserver`,
 *    `org.jetbrains.kotlinx:kotlinx-coroutines-test`, `org.conscrypt:conscrypt-openjdk-uber`,
 *    `org.xerial:sqlite-jdbc`.
 *
 * Licence names come from each artifact's own POM / LICENSE file, not from guesswork:
 * Apache-2.0 for the AndroidX, Kotlin, KotlinX, OkHttp, Apache Commons, SnakeYAML, Xerial,
 * Conscrypt, OpenTelemetry, Shizuku, sherpa-onnx and AGP artifacts; BSD-3-Clause for protobuf (Google);
 * MIT for jsoup; EPL-1.0 for JUnit 4; public domain for org.json and XZ for Java (org.tukaani:xz). No version numbers are
 * copied in here on purpose — they live in the catalog and would drift.
 */
data class LicenseEntry(
    val name: String,
    val license: String,
    val scope: LicenseScope,
    val note: String? = null,
)

/** Where a dependency is used, which is also how the page groups its rows. */
enum class LicenseScope(val label: String) {
    Runtime("In the app"),
    Debug("Debug builds only"),
    Build("Build-time only"),
    Test("Test-only"),
    Reference("Design reference"),
}

/**
 * Every dependency the two build files declare, one entry each, plus Shiina itself.
 * Add an entry here whenever a dependency is added.
 */
val SHIINA_LICENSES: List<LicenseEntry> = listOf(
    // --- ships in the app ---------------------------------------------------
    LicenseEntry("Kotlin standard library", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("AndroidX Core KTX", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("AndroidX Activity Compose", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("Jetpack Compose UI", "Apache-2.0", LicenseScope.Runtime, "compose.ui + compose.ui.graphics"),
    LicenseEntry("Compose Material 3", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("Material Icons Core", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("KotlinX Coroutines", "Apache-2.0", LicenseScope.Runtime, "core + android"),
    LicenseEntry("KotlinX Serialization JSON", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("OkHttp", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("Protocol Buffers (javalite)", "BSD-3-Clause", LicenseScope.Runtime, "Google; generated trace classes"),
    LicenseEntry("OpenTelemetry Proto", "Apache-2.0", LicenseScope.Runtime, "trace schemas extracted by :core at build time; declared by :app for OTLP export"),
    LicenseEntry("Apache Commons Compress", "Apache-2.0", LicenseScope.Runtime),
    LicenseEntry("SnakeYAML Engine", "Apache-2.0", LicenseScope.Runtime, "SKILL.md headers"),
    LicenseEntry("jsoup", "MIT", LicenseScope.Runtime, "web_fetch reads pages"),
    LicenseEntry("Shizuku API + Provider", "Apache-2.0", LicenseScope.Runtime, "optional privileged user service when Shizuku is installed and authorized"),
    LicenseEntry("sherpa-onnx", "Apache-2.0", LicenseScope.Runtime, "offline speech recognition (app/libs/sherpa-onnx-2.0.3-static.aar)"),
    LicenseEntry("XZ for Java (org.tukaani:xz)", "Public domain", LicenseScope.Runtime, "unpacks assets/runtime/rootfs.tar.xz"),
    // --- debug builds -------------------------------------------------------
    LicenseEntry("Compose UI Tooling Preview", "Apache-2.0", LicenseScope.Debug),
    // --- build time ---------------------------------------------------------
    LicenseEntry("Android Gradle Plugin", "Apache-2.0", LicenseScope.Build),
    LicenseEntry("Kotlin Gradle plugin + Compose compiler", "Apache-2.0", LicenseScope.Build),
    LicenseEntry("protobuf-gradle-plugin", "Apache-2.0", LicenseScope.Build),
    // --- tests --------------------------------------------------------------
    LicenseEntry("JUnit 4", "EPL-1.0", LicenseScope.Test),
    LicenseEntry("OkHttp MockWebServer", "Apache-2.0", LicenseScope.Test),
    LicenseEntry("KotlinX Coroutines Test", "Apache-2.0", LicenseScope.Test),
    LicenseEntry("Conscrypt (OpenJDK Uber)", "Apache-2.0", LicenseScope.Test, "TLS in core tests"),
    LicenseEntry("SQLite JDBC (Xerial)", "Apache-2.0", LicenseScope.Test, "stands in for Android SQLite"),
    LicenseEntry("org.json (JSON-java)", "Public domain", LicenseScope.Test, "JSON round-trip tests"),
    // --- Shiina itself --------------------------------------------------------
    LicenseEntry("Shiina", "Apache-2.0", LicenseScope.Runtime, "by xyn"),
)

/**
 * The rows in page order: one group per [LicenseScope] that has entries. Pure, so the
 * page itself does no filtering or ordering.
 */
fun licenseGroups(entries: List<LicenseEntry> = SHIINA_LICENSES): List<Pair<LicenseScope, List<LicenseEntry>>> =
    LicenseScope.entries.mapNotNull { scope ->
        entries.filter { it.scope == scope }.takeIf { it.isNotEmpty() }?.let { scope to it }
    }

/** Row subtitle: the licence, plus the note when there is one. Pure. */
fun licenseDetail(entry: LicenseEntry): String =
    entry.note?.takeIf { it.isNotBlank() }?.let { "${entry.license} · $it" } ?: entry.license

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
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

val gitHash: String = runCatching {
    providers.exec { commandLine("git", "rev-parse", "--short=7", "HEAD") }.standardOutput.asText.get().trim()
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: "dev"

/**
 * Monotonic per-build number. CI passes the workflow run number so every
 * published build outranks the last one: Android accepts it as an update and
 * the in-app updater (update/Updater.kt) can tell "newer" from "current".
 * Absent locally, the version stays the plain source default.
 */
val buildNumber: Int = (System.getenv("SHIINA_BUILD_NUMBER") ?: "").trim().toIntOrNull() ?: 0

android {
    namespace = "com.example.shiina"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.shiina"
        minSdk = 29
        targetSdk = 35
        versionCode = 1000 + buildNumber
        versionName = if (buildNumber > 0) "0.1.$buildNumber" else "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "GIT_HASH", "\"$gitHash\"")
        buildConfigField("String", "REPO_URL", "\"https://github.com/daryllvelonio2-bit/shiina\"")
    }

    signingConfigs {
        // One checked-in debug key, so every build has the same signature and an
        // installed Shiina can replace itself through Android's installer. A
        // per-runner generated debug key made that impossible (signature
        // mismatch). Debug-only: never used to sign a release build.
        val sharedDebug = rootProject.file("ci/ci-debug.keystore")
        if (sharedDebug.isFile) {
            getByName("debug") {
                storeFile = sharedDebug
                storePassword = "android"
                keyAlias = "shiinadebug"
                keyPassword = "android"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }

    androidResources {
        // The bundled sandbox runtime (assets/runtime/rootfs.tar.xz) is
        // already xz-compressed; storing it uncompressed keeps the exact
        // bytes RootfsInstaller SHA-256-checks at first-run install.
        noCompress += "xz"
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
            // Offline recognition (sherpa-onnx AAR) ships arm64-v8a only; the
            // AAR's other-ABI sherpa/onnxruntime libs are excluded by prefix
            // (Shiina parity). Other libraries' other ABIs are unaffected.
            excludes += listOf("armeabi-v7a", "x86", "x86_64").flatMap { abi ->
                listOf("lib/$abi/libsherpa-onnx*.so", "lib/$abi/libonnxruntime*.so")
            }
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
}

// Robolectric downloads android-all-instrumented itself (outside Gradle's
// repositories), defaulting to Maven Central which rate-limits GitHub Actions.
// On CI use the same GCS Maven Central mirror as settings.gradle.kts (DELTA M40).
tasks.withType<Test>().configureEach {
    if (System.getenv("CI") == "true") {
        systemProperty("robolectric.dependency.repo.id", "gcs-mirror")
        systemProperty(
            "robolectric.dependency.repo.url",
            "https://maven-central.storage-download.googleapis.com/maven2/",
        )
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // P238 OTLP export: runrecords/OtlpSender.kt sends to the configured traces
    // endpoint. The generated io.opentelemetry.proto.* lite types live in :core
    // (core's traceSchemas/protobuf generation); libs.protobuf.lite is the
    // :app compile/runtime dep for them, exactly Shiina's app dep
    // (Shiina app/build.gradle.kts:124). libs.otel.proto stays :core
    // traceSchemas-only (build-time schema extraction) — not an :app dep.
    implementation(libs.protobuf.lite)
    // Phone helper transports (P94-P100): Shizuku UserService binder API.
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    // Offline voice recognition (P152): sherpa-onnx 2.0.3 static (onnxruntime
    // statically linked), not on Maven — pinned in app/libs with SHA-256 in
    // app/libs/README.md (upstream k2-fsa sherpa-onnx v2.0.3 AAR, unmodified).
    implementation(files("libs/sherpa-onnx-2.0.3-static.aar"))
    // Sandbox rootfs unpack (P138): XZInputStream for assets/runtime/rootfs.tar.xz.
    implementation(libs.xz)
    // IMP-161: real-time glass backdrop blur (Haze RenderEffect path on
    // API 31+, translucent scrim fallback below). Pinned in the version
    // catalog; 1.6.0 targets Compose 1.8 / Kotlin 2.1.
    implementation(libs.haze)
    debugImplementation(libs.compose.ui.tooling.preview)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // Pure JSON helpers in settings stores (Provider/Memory/MCP/Skills) round-trip
    // through org.json on the JVM: android.jar's stub throws "not mocked" there.
    testImplementation(libs.org.json)
    // P2 memory tests run the SQLite store over JDBC on the JVM (the shipped
    // app uses Android's framework SQLite through the same seam).
    testImplementation(libs.sqlite.jdbc)
    // IMP-198: instrumented a11y/screenshot regression seams run on the
    // emulator in CI; Robolectric covers the same Compose trees on the JVM
    // for fast local signal (no emulator needed for those).
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.compose.ui.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.compose.ui.test.junit4)
}

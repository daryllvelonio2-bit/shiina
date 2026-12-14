# MyMikaApp

A new Kotlin Android app scaffolded following Mika (github.com/wangzan101/Mika) structure, trimmed to a starter.

## Structure (follows Mika)

| Mika | Here |
|---|---|
| `settings.gradle.kts`: google + mavenCentral + GCS mirror, `FAIL_ON_PROJECT_REPOS`, `:core` + `:app` | same |
| `gradle/libs.versions.toml`: Kotlin 2.1.20, AGP 8.7.3, Compose BOM 2024.12.01 | same versions, trimmed deps |
| `:core` pure Kotlin/JVM module | `:core` (`Greeter`) with JVM unit tests |
| `:app` Compose Material3, compileSdk 36 / minSdk 29 / targetSdk 35, Java 17, `BuildConfig.GIT_HASH` | same |

Deliberately not copied from Mika: accessibility service, sandbox/Shizuku, protobuf, ML Kit, sherpa-onnx, and its large permission set. Add them only when a feature needs them.

## Build

```bash
./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

Requires JDK 17 and Android SDK 36 (platforms + build-tools) at `~/Android/Sdk` (`local.properties` is git-ignored).

## Rename to your own app

1. Change `applicationId`/`namespace` in `app/build.gradle.kts` and move packages under `app/src/main/java/com/example/mymikaapp/` and `core/src/main/kotlin/com/example/mymikaapp/`.
2. Change `rootProject.name` in `settings.gradle.kts` and `app_name` in `app/src/main/res/values/strings.xml`.
3. `git init` has already been run; commit the rename separately.

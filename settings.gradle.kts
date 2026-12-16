// Maven Central rate-limits GitHub Actions (429). Gradle only falls through to the next repository on
// 404, never on a 429, so the mirror in second position never rescued a CI run: on CI, resolve from the
// Maven Central mirror on Google Cloud Storage first and keep mavenCentral() as the fallback. Local
// builds keep mavenCentral() first (some networks cannot reach the GCS mirror) with the mirror behind it.
// pluginManagement is evaluated before the other blocks, so both blocks decide for themselves.
pluginManagement {
    val gcsMirror = "https://maven-central.storage-download.googleapis.com/maven2/"
    val onCi = System.getenv("CI") == "true"
    repositories {
        google()
        if (onCi) maven(gcsMirror)
        mavenCentral()
        if (!onCi) maven(gcsMirror)
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    val gcsMirror = "https://maven-central.storage-download.googleapis.com/maven2/"
    val onCi = System.getenv("CI") == "true"
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (onCi) maven(gcsMirror)
        mavenCentral()
        if (!onCi) maven(gcsMirror)
    }
}
rootProject.name = "Shiina"
include(":core", ":app")
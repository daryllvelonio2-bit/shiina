package com.example.shiina.core.learn.knowledge

import org.junit.Assert.assertTrue
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files

/** Temporary resource directory: writes [files] (relative path -> content), validates and builds the index by the same rules as at build time, and returns a loader with it on the classpath. */
fun fixtureLoader(files: Map<String, String>): ClassLoader {
    val root = Files.createTempDirectory("kn").toFile().apply { deleteOnExit() }
    files.forEach { (p, t) -> File(root, p).apply { parentFile.mkdirs() }.writeText(t) }
    val r = KnowledgeIndex.build(root)
    assertTrue(r.errors.toString(), r.errors.isEmpty())
    File(root, KnowledgeIndex.RESOURCE).apply { parentFile.mkdirs() }.writeText(KnowledgeIndex.encode(r.entries))
    return URLClassLoader(arrayOf(root.toURI().toURL()), null)
}

fun testCatalog(vararg files: Pair<String, String>): GuideCatalog = GuideCatalog.loadBundled(fixtureLoader(mapOf(*files)))

private fun list(xs: List<String>) = xs.joinToString(", ", "[", "]") { "\"$it\"" }

fun appMd(name: String, packages: List<String>, sites: List<String> = emptyList(), body: String = "Body $name", extra: String = "") =
    "knowledge/apps/$name/APP.md" to "---\nname: $name\ndisplay: $name\npackages: ${list(packages)}\nsites: ${list(sites)}\nopen: $name\n" +
        "description: description of $name\n$extra---\n$body\n"

fun siteMd(name: String, apps: List<String> = emptyList(), body: String = "Body $name", domains: List<String> = listOf(name)) =
    "knowledge/sites/$name/SITE.md" to "---\nname: $name\ndisplay: $name\ndomains: ${list(domains)}\napps: ${list(apps)}\nopen: $name\n" +
        "mode: desktop\ndescription: description of $name\n---\n$body\n"

fun skillMd(name: String, display: String = name, apps: List<String> = emptyList(), sites: List<String> = emptyList(), body: String = "## Steps\n\nBody $name", extra: String = "") =
    "skills/$name/SKILL.md" to "---\nname: $name\ndisplay: $display\ndescription: description of $name\napps: ${list(apps)}\nsites: ${list(sites)}\n" +
        "$extra---\n$body\n"

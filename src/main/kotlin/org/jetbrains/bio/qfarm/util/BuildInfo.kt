package org.jetbrains.bio.qfarm.util

import java.io.File
import java.util.jar.JarFile

/**
 * Version and commit of the running QFARM jar, stamped into its manifest at build time (build.gradle.kts, shadowJar).
 * All null when QFARM does not run from a built jar (e.g. from the IDE's class folders) or the build had no git.
 */
object BuildInfo {
    private val attributes: Map<String, String> by lazy {
        runCatching {
            val location = BuildInfo::class.java.protectionDomain.codeSource.location
            val file = File(location.toURI())
            if (!file.isFile) return@runCatching emptyMap()
            JarFile(file).use { jar ->
                jar.manifest?.mainAttributes?.entries?.associate { (k, v) -> k.toString() to v.toString() } ?: emptyMap()
            }
        }.getOrDefault(emptyMap())
    }

    private fun attr(name: String): String? = attributes[name]?.takeIf { it.isNotBlank() }

    /** Version and build number of the jar, e.g. "0.1.57". */
    val version: String? get() = attr("Implementation-Version")

    /** Full git commit the jar was built from. */
    val commit: String? get() = attr("QFARM-Commit")

    /** The jar was built with uncommitted changes to tracked files; null when unknown. */
    val dirty: Boolean? get() = attr("QFARM-Dirty")?.toBooleanStrictOrNull()
}

package org.jetbrains.bio.qfarm

import com.github.ajalt.clikt.core.subcommands
import java.util.random.RandomGeneratorFactory

fun main(args: Array<String>) {
    // Must run before anything touches io.jenetics.util.RandomRegistry.
    useAvailableJeneticsDefaultRandom()
    // numbers in every output use a dot as decimal mark, whatever the machine's language setting
    // (a German locale wrote rules as "y ∈ [18,2548, 27,3495]")
    java.util.Locale.setDefault(java.util.Locale.ROOT)

    RootCommand()
        .subcommands(
            SearchCommand(),
            ValidateCommand(),
            CheckCommand(),
            AnalyzeCommand()
        )
        .main(args)
}

private const val JENETICS_DEFAULT_RANDOM_KEY = "io.jenetics.util.defaultRandomGenerator"
private const val JENETICS_DEFAULT_RANDOM = "L64X256MixRandom"
private const val JRE_FALLBACK_RANDOM = "SplittableRandom"

/**
 * Lets QFARM run on a plain JRE.
 *
 * Jenetics' RandomRegistry resolves its default generator ("L64X256MixRandom") in its static
 * initializer. On Java 17-22 that algorithm lives in the `jdk.random` module, which some JREs
 * (e.g. Arch `jre21-openjdk-headless`, jlink images built from jdeps output) do not contain, so
 * the first use of RandomRegistry fails with ExceptionInInitializerError. Since Java 23 the
 * algorithm is part of `java.base`.
 *
 * Only when the algorithm is missing, the default is switched to SplittableRandom (in java.base).
 * Jenetics creates the default generator per thread, so a non-thread-safe generator is fine.
 * `search` never draws from this default (initializeRandomGenerator replaces it first);
 * `validate` uses it on worker threads. An explicit `-Dio.jenetics.util.defaultRandomGenerator=...`
 * always wins.
 */
private fun useAvailableJeneticsDefaultRandom() {
    if (System.getProperty(JENETICS_DEFAULT_RANDOM_KEY) != null) return
    val available = RandomGeneratorFactory.all().anyMatch { it.name() == JENETICS_DEFAULT_RANDOM }
    if (!available) System.setProperty(JENETICS_DEFAULT_RANDOM_KEY, JRE_FALLBACK_RANDOM)
}

package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/** What makes two rules duplicates (--dedupe). */
@Serializable
enum class DedupeKey {
    /** Keep every rule (also turns off the covered-rows step of --final-front thin/lasso). */
    OFF,

    /** Same attributes with the same bounds in values (lo, hi). */
    BOUNDS,

    /** Same attributes with the same bounds in percentiles (pLeft, pRight). */
    PERCENTILES,

    /** Same attributes with percentile bounds equal after rounding to [DedupeParams.roundStep]. */
    ROUNDED,

    /** Same covered rows (what --final-front thin/lasso do by default). */
    ROWS,

    /** Same (support, positives) whatever the attributes and bounds. */
    METRICS,

    /** Covered rows overlap by Jaccard >= [DedupeParams.jaccard]. */
    NEAR
}

/** When duplicates are removed (--dedupe-when). */
@Serializable
enum class DedupeWhen {
    /** Only the final front of each full evolution (post-evolution cleaning). */
    FINAL,

    /** At the start of every generation of a full evolution (replaced, see [DedupeReplace]), and the final front. */
    GENERATION
}

/** What replaces a duplicate removed from the population (--dedupe-replace). */
@Serializable
enum class DedupeReplace {
    /** The duplicate's genes, mutated: stays near the front. */
    MUTATE,

    /** A new random rule: more diversity. */
    RANDOM
}

/**
 * Duplicate rules. [key] null = the behaviour before this option: no cleaning with --final-front all, covered-rows
 * cleaning inside --final-front thin/lasso. Cheap evolutions are never affected.
 *
 * Class defaults = the settings of earlier versions (`search --profile legacy`); validate uses them for logs
 * written before a setting existed. The search CLI defaults to `--profile v2` (see SearchCommand).
 */
@Serializable
data class DedupeParams(
    val key: DedupeKey? = null,
    val whenTo: DedupeWhen = DedupeWhen.FINAL,
    val replace: DedupeReplace = DedupeReplace.MUTATE,
    val jaccard: Double = 0.98,
    val roundStep: Double = 0.005,
    /**
     * LOG_ONLY analysis: count duplicates in the population every generation (stop_calibration.jsonl). Costly on large data
     * (covered rows of every individual), so off by default (--log-duplicates to switch on).
     */
    val logDuplicates: Boolean = false,
) {
    init {
        require(jaccard in 0.5..1.0) { "jaccard must be in [0.5, 1], was $jaccard" }
        require(roundStep > 0.0 && roundStep < 0.5) { "roundStep must be in (0, 0.5), was $roundStep" }
    }

    /** Cleaning of the final front is requested (any key, also OFF: then thin/lasso keep duplicates). */
    val final: Boolean get() = key != null

    /** Cleaning of the population in every generation. */
    val perGeneration: Boolean get() = key != null && key != DedupeKey.OFF && whenTo == DedupeWhen.GENERATION
}

/** Active settings; set by the CLI (search) and restored by validate. */
var dedupeParams = DedupeParams()

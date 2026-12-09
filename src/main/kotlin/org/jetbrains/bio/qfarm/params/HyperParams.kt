package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/**
 * Run settings. [maxWidth] and [rocComparison]: class defaults = earlier versions (`search --profile legacy`, and what
 * validate assumes for old logs); the search CLI defaults to `--profile v2`, i.e. max width 1.0 and CHILD.
 */
@Serializable
data class HyperParameters(
    // PARTICULAR EVOLUTIONS
    val popSizeCheap: Int = 200,
    val maxGenCheap: Int = 100,
    val popSizeFull: Int = 500,
    val maxGenFull: Int = 500,

    // UNIVERSAL EVOLUTION
    val probabilityMutation: Double = 0.75,
    val stdMutation: Double = 0.02,

    // RULE TREE BUILDING
    val maxDepth: Int = 2,
    val maxChildren: Int = 1,
    val maxFirstChildren: Int = 4,

    // THRESHOLD CONSTRAINTS
    val minSupport: Int = 1,
    val maxSupport: Int = 1_000_000,
    val maxWidth: Double = 0.8,

    // SIGNIFICANCE PARAMS
    val alphaThreshold: Double = 0.05,
    val rocComparison: RocComparisonMode = RocComparisonMode.CHILD_PLUS_PARENT,
    val randomAucBaselineColumns: Int = 1000,
    val spearmanThreshold: Double = 0.20,

    // DATASET CHARACTERISTICS
    val dataPath: String? = null,
    val excludedColumns: List<String> = emptyList(),

    // RUN CHARACTERISTICS
    val runName: String = "test_run",
    val seed: Long = 42L,

    // RIGHT ATTRIBUTE
    val rightAttribute: String? = null,
    var lowRight: Double = 0.0,  // as percentile
    var upRight: Double = 100.0,   // as percentile
)

// now mutable so CLI can override
var hp = HyperParameters()

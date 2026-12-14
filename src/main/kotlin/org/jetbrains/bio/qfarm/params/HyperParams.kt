package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

@Serializable
data class HyperParameters(
    // PARTICULAR EVOLUTIONS
    val popSizeCheap: Int = 200,
    val maxGenCheap: Int = 100,
    val popSizeFull: Int = 500,
    val maxGenFull: Int = 500,
    /** Jenetics maximalPhenotypeAge: rules older than this are replaced by random ones; 0 = the generation cap (none
     *  replaced for age). 70 = the Jenetics default used before the option existed. */
    val maxRuleAge: Int = 70,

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
    val maxWidth: Double = 1.0,

    // SIGNIFICANCE PARAMS
    val alphaThreshold: Double = 0.05,
    val rocComparison: RocComparisonMode = RocComparisonMode.CHILD,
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

package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/**
 * What the full evolution does about regions its first front leaves uncovered (a second mode, or the
 * rest of a region that one front of nested boxes cannot cover).
 */
@Serializable
enum class MultimodalityMode {
    /** One epoch, as before. */
    OFF,

    /**
     * ANALYSIS: one epoch as before, then the coverage test runs once and its decision is written to
     * tree.jsonl; no further epoch is run, so the rules are those of OFF.
     */
    LOG_ONLY,

    /**
     * Epochs decided online: after each epoch the coverage test asks whether the positives the
     * accepted rules do not explain still form a significant region; if so the same population
     * continues on re-weighted positives, with seeds in that region (at most [MultimodalityParams.maxEpochs]).
     */
    EPOCHS
}

/** Which coverage test decides whether another epoch runs. */
@Serializable
enum class CoverageTestKind {
    /**
     * Level sets of the rows the rules do not explain (explained-ness below explainedThreshold), against their own rate.
     * Also fires on graded edges that wide rules already predict (Friedman #1: 40 of 45 evolutions), so mostly runs
     * epochs that are then dropped; kept for comparison.
     */
    LEVEL_SETS,

    /**
     * Fit of the whole rule set: regions with clearly more positives than the rules predict there (each row
     * predicted by the confidence of the most specific rule covering it, the base rate if none), calibrated
     * with labels drawn from the predictions.
     */
    FRONT_FIT
}

/**
 * How the coverage test treats nodes with 3 or more attributes (nodes with 1 or 2 attributes always use
 * the normal grid).
 */
@Serializable
enum class HighDimTest {
    /** As before: normal grid up to [MultimodalityParams.maxDimensions] attributes, no test above. */
    SKIP,

    /**
     * A coarser grid for 3+ attributes ([MultimodalityParams.coarseRowsPerCell] rows per cell), at any depth. Cells are
     * read on their own: with 3 bins per attribute the 3^d neighbour window would span the whole grid.
     */
    COARSE,

    /**
     * A fixed 2-D space at any depth: the new attribute x the parent's prediction (confidence of the parent
     * rule covering the row most specifically). The seed box comes from the rows of the flagged region.
     */
    PROJECTED
}

/**
 * Settings of the online epochs of the full evolution (cheap evolutions are never affected).
 *
 * After an epoch:
 *  1. explained-ness of each positive row = the best (LB - base) / (bestLB - base) over the accepted
 *     rules covering it, clipped to [0, 1], where LB is the Wilson lower bound of a rule's confidence
 *     ([wilsonZ]) and bestLB the largest LB among the accepted rules;
 *  2. coverage test ([coverageTest]; FRONT_FIT by default, see [CoverageTestKind]). LEVEL_SETS runs
 *     on the rows the rules do not explain (explained-ness below [explainedThreshold];
 *     explained-ness is computed for every row from the rules covering it, so the explained area
 *     leaves the test with its positives and negatives): level sets on a grid of equal-count
 *     percentile bins (k = (rows / [rowsPerCell])^(1/d) between [minBins] and [maxBins]), cells
 *     smoothed over their 3^d neighbourhood, elevated when the Wilson lower bound of their positive
 *     rate beats the rate of the remaining rows, connected regions; "something is left" when the
 *     largest region holds more positives than in each of [shuffles] label shuffles;
 *  3. if something is left: positive weights (1 - explained-ness)^[weightPower], the worst
 *     [seedFraction] of the population replaced by rules inside that region, another epoch;
 *  4. new rules are accepted only if their Wilson lower bound beats the base rate, and the epoch is
 *     dropped when it raises the AUC of the accepted rules (rows scored by the best lower bound of the
 *     rules covering them) by less than [minAucGain].
 * Nodes with more than [maxDimensions] attributes are not tested (one epoch).
 *
 * Class defaults = the settings of earlier versions (`search --profile legacy`); validate uses them for logs
 * written before a setting existed. The search CLI defaults to `--profile v2` (see SearchCommand).
 */
@Serializable
data class MultimodalityParams(
    val mode: MultimodalityMode = MultimodalityMode.OFF,
    /** Coverage test used after each epoch (see [CoverageTestKind]). */
    val coverageTest: CoverageTestKind = CoverageTestKind.FRONT_FIT,
    val maxEpochs: Int = 4,
    val explainedThreshold: Double = 0.5,
    val weightPower: Double = 2.0,
    val shuffles: Int = 19,
    val wilsonZ: Double = 1.645,
    val minAucGain: Double = 0.005,
    val seedFraction: Double = 1.0 / 3.0,
    val maxDimensions: Int = 3,
    val rowsPerCell: Int = 8,
    val minBins: Int = 4,
    val maxBins: Int = 20,
    /** Treatment of nodes with 3 or more attributes (see [HighDimTest]). */
    val highDimTest: HighDimTest = HighDimTest.SKIP,
    /** Rows per cell of the coarse grid (HighDimTest.COARSE). */
    val coarseRowsPerCell: Int = 40,
    /** Fewest bins per attribute of the coarse grid. */
    val coarseMinBins: Int = 3,
    /** Online epochs also in cheap evolutions (--multimodality-cheap epochs; needs mode EPOCHS). */
    val cheap: Boolean = false,
    /** Cap on the epochs of one cheap evolution (--max-epochs-cheap). */
    val cheapMaxEpochs: Int = 2,
) {
    init {
        require(maxEpochs >= 1) { "maxEpochs must be >= 1, was $maxEpochs" }
        require(cheapMaxEpochs >= 1) { "cheapMaxEpochs must be >= 1, was $cheapMaxEpochs" }
        require(explainedThreshold in 0.0..1.0) { "explainedThreshold must be in [0, 1], was $explainedThreshold" }
        require(weightPower > 0.0) { "weightPower must be > 0, was $weightPower" }
        require(shuffles >= 1) { "shuffles must be >= 1, was $shuffles" }
        require(wilsonZ > 0.0) { "wilsonZ must be > 0, was $wilsonZ" }
        require(minAucGain >= 0.0) { "minAucGain must be >= 0, was $minAucGain" }
        require(seedFraction in 0.0..1.0) { "seedFraction must be in [0, 1], was $seedFraction" }
        require(maxDimensions >= 1) { "maxDimensions must be >= 1, was $maxDimensions" }
        require(rowsPerCell >= 1 && minBins >= 2 && maxBins >= minBins) { "invalid grid settings" }
        require(coarseRowsPerCell >= 1 && coarseMinBins >= 2 && maxBins >= coarseMinBins) { "invalid coarse grid settings" }
    }
}

/** Active settings; mutable so that the CLI (search) and validate can set them. */
var multimodalityParams = MultimodalityParams()

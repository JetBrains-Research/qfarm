package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/** How a row is scored from a node's rules (ROC, AUC, DeLong, level-1 baseline). */
@Serializable
enum class RocScore {
    /** Number of covering rules (the score of earlier versions). */
    COUNT,

    /**
     * Confidence of the most specific covering rule (smallest support), base rate if none: on nested rules this is
     * a weighted count with weights = confidence gain over the next wider rule. The coverage test's prediction.
     */
    GAIN,

    /** Sum of the non-negative logistic weights of the covering rules (weights fitted on the node's rules). */
    FITTED
}

/**
 * How rows are scored from a full evolution's rules (ROC/AUC, DeLong, level-1 baseline) and how cheap candidates are
 * ranked. A node reports every rule of its full evolution (after --dedupe); children are seeded with them.
 *
 */
@Serializable
data class FinalFrontParams(
    val score: RocScore = RocScore.FITTED,
    /** Ridge of the logistic fit behind --roc-score fitted (mean-deviance scale; shrinks the weights of nested rules). */
    val fitRidge: Double = 1e-3,
    /** Rank cheap candidates with the same --roc-score as full evolutions (false: number of covering rules). */
    val cheapScore: Boolean = true,
    /**
     * Level-1 random-AUC test on the count score (and a count baseline) whatever --roc-score is (--level1-score count).
     * The count statistic has the tighter null distribution, so weak single attributes pass more often; false: the test
     * uses --roc-score.
     */
    val level1Count: Boolean = true,
    /** Fitted score: fall back to the count score when it ranks the training rows worse by more than this AUC. */
    val fitFallbackGap: Double = 0.005,
) {
    init {
        require(fitRidge >= 0.0) { "fitRidge must be >= 0" }
    }

    /** True when rows are not scored by the count of covering rules (then the score is fitted or gain). */
    val active: Boolean get() = score != RocScore.COUNT
}

/** Active settings; mutable so that the CLI (search) and validate can set them. */
var finalFrontParams = FinalFrontParams()

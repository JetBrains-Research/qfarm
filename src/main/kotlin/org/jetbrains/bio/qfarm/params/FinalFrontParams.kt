package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/**
 * Which rules a node reports after its full evolution (the "final front"). The selected rules drive everything
 * that is reported or compared: ROC/AUC, DeLong, MERGE, front distance, label bars, front plots, representative
 * rules, tree.jsonl. Children's seeds and the coverage test inside the epoch loop keep all rules.
 * Cheap evolutions are never affected. ALL + COUNT is the behaviour before this option existed.
 */
@Serializable
enum class FinalFrontMode {
    /** Every accepted rule (as before). */
    ALL,

    /** Per epoch, the K rules of its Pareto front that maximise the 2-D hypervolume (support, confidence). */
    THIN,

    /** L1-penalised logistic regression on the rule indicators with non-negative weights; K rules kept. */
    LASSO,

    /** As LASSO with weights of any sign (plain RuleFit selection), for reference. */
    LASSO_SIGNED
}

/** How a row is scored from the reported rules (ROC, AUC, DeLong). */
@Serializable
enum class RocScore {
    /** Number of covering rules (as before). */
    COUNT,

    /**
     * Confidence of the most specific covering rule (smallest support), base rate if none: on nested rules this is
     * a weighted count with weights = confidence gain over the next wider rule. The coverage test's prediction.
     */
    GAIN,

    /** Linear predictor of a logistic model refitted on the reported rules (non-negative weights unless LASSO_SIGNED). */
    FITTED
}

/** How K is chosen. */
@Serializable
enum class FinalKRule {
    /** K = [FinalFrontParams.k]. */
    FIXED,

    /** K = [FinalFrontParams.kFrontFraction] x the size of the node's epoch-1 front. */
    FRONT,

    /** K = [FinalFrontParams.kPerPopulation] x population size. */
    POPULATION,

    /** K = [FinalFrontParams.kPerSqrtRows] x sqrt(rows). */
    ROWS
}

/** How THIN splits K between the epochs of a node. */
@Serializable
enum class EpochSplit {
    /** In proportion to the size of each epoch's Pareto front. */
    SIZE,

    /** Equally. */
    EQUAL,

    /** In proportion to each epoch's AUC contribution (epoch 1: its AUC above 0.5; later epochs: their AUC gain). */
    GAIN
}

/**
 * Which rules a full evolution's node reports and how rows are scored from them (ROC/AUC, DeLong, level-1 baseline).
 *
 * Class defaults = the settings of earlier versions (`search --profile legacy`); validate uses them for logs
 * written before a setting existed. The search CLI defaults to `--profile v2` (see SearchCommand).
 */
@Serializable
data class FinalFrontParams(
    val mode: FinalFrontMode = FinalFrontMode.ALL,
    val score: RocScore = RocScore.COUNT,
    val kRule: FinalKRule = FinalKRule.FIXED,
    val k: Int = 40,
    val kFrontFraction: Double = 0.25,
    val kPerPopulation: Double = 0.08,
    val kPerSqrtRows: Double = 0.4,
    val split: EpochSplit = EpochSplit.SIZE,
    /** LASSO: the most confident rules of each epoch that are always kept (not penalised). */
    val protectTop: Int = 2,
    /** Share of ridge in the elastic-net penalty (keeps nested, correlated rules from being picked at random). */
    val ridgeShare: Double = 0.05,
    /** THIN: rules with the best Wilson lower bound (z = 1.645) of each epoch that are always kept; 0 = pure hypervolume. */
    val thinProtect: Int = 0,
    /** Ridge of the logistic fit behind --roc-score fitted (mean-deviance scale; shrinks the weights of nested rules). */
    val fitRidge: Double = 1e-3,
    /** Rank cheap candidates with the same --roc-score as full evolutions (false: number of covering rules, as before). */
    val cheapScore: Boolean = false,
    /**
     * Level-1 random-AUC test on the count score (and a count baseline) whatever --roc-score is (--level1-score count).
     * The count statistic has the tighter null distribution, so weak single attributes pass more often; false: the test
     * uses --roc-score (as since --roc-score existed).
     */
    val level1Count: Boolean = false,
    /** Fitted score: fall back to the count score when it ranks the training rows worse by more than this AUC. */
    val fitFallbackGap: Double = 0.005,
) {
    init {
        require(k >= 1) { "k must be >= 1, was $k" }
        require(kFrontFraction > 0.0 && kPerPopulation > 0.0 && kPerSqrtRows > 0.0) { "adaptive K factors must be > 0" }
        require(protectTop >= 0) { "protectTop must be >= 0" }
        require(thinProtect >= 0) { "thinProtect must be >= 0" }
        require(fitRidge >= 0.0) { "fitRidge must be >= 0" }
        require(ridgeShare in 0.0..1.0) { "ridgeShare must be in [0, 1]" }
    }

    /** True when the reported rules or their score differ from the old behaviour. */
    val active: Boolean get() = mode != FinalFrontMode.ALL || score != RocScore.COUNT

    /** K for a node. */
    fun kFor(epoch1FrontSize: Int, populationSize: Int, rows: Int): Int = when (kRule) {
        FinalKRule.FIXED -> k
        FinalKRule.FRONT -> Math.round(kFrontFraction * epoch1FrontSize).toInt()
        FinalKRule.POPULATION -> Math.round(kPerPopulation * populationSize).toInt()
        FinalKRule.ROWS -> Math.round(kPerSqrtRows * kotlin.math.sqrt(rows.toDouble())).toInt()
    }.coerceAtLeast(2)
}

/** Active settings; mutable so that the CLI (search) and validate can set them. */
var finalFrontParams = FinalFrontParams()

package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.params.MultimodalityMode

/** One epoch of a full evolution. Epoch 1 is the evolution as it ran before epochs existed. */
data class EpochRecord(
    val epoch: Int,
    /** Generations run in this epoch. */
    val generations: Long,
    /** Generation (absolute) on which the stop rule ended the epoch; null if it ran to the cap. */
    val stopGeneration: Long?,
    /** Rules on the epoch's own (weighted) Pareto front. */
    val frontRules: Int,
    /** Of those, rules whose raw Wilson lower bound beats the base rate (all of them in epoch 1). */
    val acceptedRules: Int,
    /** False when the epoch was dropped (AUC gain below the threshold). */
    val kept: Boolean,
    /** AUC gain of the accepted rules from this epoch (best-lower-bound scores); null for epoch 1. */
    val aucGain: Double?
)

/** A coverage test run after [afterEpoch]; it decided whether epoch afterEpoch + 1 ran. */
data class CoverageTestRecord(val afterEpoch: Int, val result: CoverageResult)

/** Everything the online epochs did in one full evolution (reported per node in tree.jsonl). */
data class EpochsSummary(
    val mode: MultimodalityMode,
    val epochs: List<EpochRecord>,
    val tests: List<CoverageTestRecord>,
    /** AUC of the final rule set with rows scored by the best Wilson lower bound of the covering rules. */
    val aucBestLowerBound: Double,
    val maxEpochs: Int
) {
    val epochsRun: Int get() = epochs.size
    val epochsKept: Int get() = epochs.count { it.kept }

    /** The cap was reached and the test after the last epoch still found something left. */
    val capHit: Boolean get() = epochsRun >= maxEpochs && tests.lastOrNull()?.let { it.afterEpoch == epochsRun && it.result.go } == true
}

/** Run-wide counts of the online epochs (reported in the tree.jsonl summary). */
/** Epoch counts summed over the full evolutions of the run (cheap ones in [CheapEpochTotals]). */
object EpochTotals : EpochCounter()

/** Epoch counts of the cheap evolutions (--multimodality-cheap epochs). */
object CheapEpochTotals : EpochCounter()

open class EpochCounter {
    private var evolutions = 0
    private var withExtraEpochRun = 0
    private var withExtraEpochKept = 0
    private var capHits = 0
    private var tests = 0
    private var testsGo = 0

    @Synchronized
    fun add(s: EpochsSummary) {
        evolutions++
        if (s.epochsRun > 1) withExtraEpochRun++
        if (s.epochsKept > 1) withExtraEpochKept++
        if (s.capHit) capHits++
        tests += s.tests.count { it.result.skipped == null }
        testsGo += s.tests.count { it.result.go }
    }

    @Synchronized
    fun snapshot(): Map<String, Int> = linkedMapOf(
        "evolutions" to evolutions, "with_extra_epoch_run" to withExtraEpochRun, "with_extra_epoch_kept" to withExtraEpochKept,
        "cap_hits" to capHits, "coverage_tests" to tests, "coverage_tests_go" to testsGo
    )

    @Synchronized
    fun reset() {
        evolutions = 0; withExtraEpochRun = 0; withExtraEpochKept = 0; capHits = 0; tests = 0; testsGo = 0
    }
}

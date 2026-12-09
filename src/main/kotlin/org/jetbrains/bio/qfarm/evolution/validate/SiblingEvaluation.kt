package org.jetbrains.bio.qfarm.evolution.validate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.evaluation.fronts.frontDistance
import org.jetbrains.bio.qfarm.evaluation.random.RandomAucBaseline
import org.jetbrains.bio.qfarm.evaluation.random.bonferroniCorrect
import org.jetbrains.bio.qfarm.evaluation.random.empiricalAucPValueGreater
import org.jetbrains.bio.qfarm.evolution.ScoredFront
import org.jetbrains.bio.qfarm.evolution.fullTopRange
import org.jetbrains.bio.qfarm.output.logs.PrerenderedPlots
import org.jetbrains.bio.qfarm.output.logs.ensurePath
import org.jetbrains.bio.qfarm.output.logs.renderStepPlots
import org.jetbrains.bio.qfarm.params.CYAN
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.statistics.delong.DeLong
import org.jetbrains.bio.qfarm.statistics.delong.DeLongResult
import org.jetbrains.bio.qfarm.util.readLHS

/** Everything about one rule that depends only on its parent's front, computed for all siblings at once. */
internal data class EvaluatedRule(
    val front: ScoredFront,
    val delong: DeLongResult?,
    val auc: Double?,
    val randomAucP: Double?,
    val randomAucAdjustedP: Double?,
    val meta: Map<String, Any?>,
    val plots: PrerenderedPlots,
    /** The sibling group's wall-clock time divided by its size (siblings run in parallel). */
    val evolutionSeconds: Double = 0.0
)

/**
 * Evolves all siblings of one parent in parallel and computes what depends only on the parent:
 * the ROC test (random-AUC baseline at level 1, DeLong against the parent below) and the plots.
 * The parent must already be in [frontMap] and recorded in the tree.
 */
internal fun evaluateSiblings(
    prefix: List<Int>,
    group: List<DecodedRule>,
    frontMap: Map<List<Int>, ScoredFront>,
    level1TestCount: Int
): Map<List<Int>, EvaluatedRule> {

    val parent =
        resolveParent(prefix, frontMap)

    // the plots read the parent's node; it exists already, this only fetches it
    ensurePath(prefix)

    if (group.size > 1) {
        println(
            "\n$CYAN Re-evaluating ${group.size} siblings of " +
                    "${if (prefix.isEmpty()) "the empty rule" else readLHS(prefix)} in parallel $RESET"
        )
    }

    val startNano =
        System.nanoTime()

    val results =
        runBlocking {
            group.map { decoded ->
                async(Dispatchers.Default) {
                    decoded.attrs to evaluateOne(decoded, parent, level1TestCount)
                }
            }.awaitAll()
        }

    val secondsPerRule =
        (System.nanoTime() - startNano) / 1_000_000_000.0 / group.size

    return results.associate { (attrs, rule) ->
        attrs to rule.copy(evolutionSeconds = secondsPerRule)
    }
}

private fun evaluateOne(
    decoded: DecodedRule,
    parent: ParentContext,
    level1TestCount: Int
): EvaluatedRule {

    val isLevel1 =
        decoded.prefix.isEmpty()

    val front =
        fullTopRange(
            attributes =
                decoded.attrs,
            parentFront =
                parent.frontForEvolution,
            parentEpochs =
                parent.scored?.seedEpochs,
            parentReported =
                parent.scored?.front,
            parentReportedEpochs =
                parent.scored?.evolution?.ruleEpochs
        )

    val delong =
        if (!isLevel1) {
            val parentScored =
                parent.scored
                    ?: error(
                        "Missing parent front for " +
                                readLHS(decoded.attrs)
                    )

            DeLong.compare(
                datasetWithHeader.labels,
                parentScored.scores,
                front.scores
            )
        } else {
            null
        }

    val auc =
        if (isLevel1) {
            AUC.compute(
                datasetWithHeader.labels,
                if (org.jetbrains.bio.qfarm.params.finalFrontParams.level1Count)
                    org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores(front.front)
                else front.scores
            )
        } else {
            delong?.auc2
        }

    val randomAucP =
        if (isLevel1) {
            RandomAucBaseline.requireReady()

            empiricalAucPValueGreater(
                observedAuc =
                    auc
                        ?: error(
                            "Missing level-1 AUC"
                        ),
                randomAucs =
                    RandomAucBaseline.aucs
            )
        } else {
            null
        }

    val randomAucAdjustedP =
        if (isLevel1) {
            bonferroniCorrect(
                rawP =
                    randomAucP
                        ?: error(
                            "Missing level-1 random AUC p-value"
                        ),
                nTests =
                    level1TestCount
            )
        } else {
            null
        }

    val improvement =
        parent.scored?.let {
            frontDistance(
                it.front,
                front.front
            )
        } ?: 0.0

    val meta =
        mapOf(
            "depth" to decoded.attrs.size,
            "improvement" to improvement,

            "deLong" to delong,

            "auc" to auc,
            "randomAucP" to randomAucP,
            "randomAucAdjustedP" to
                    randomAucAdjustedP
        )

    val plots =
        renderStepPlots(
            prefix = decoded.prefix,
            addition = decoded.addition,
            scoredFront = front,
            parentScoredFront = parent.scored,
            meta = meta
        )

    return EvaluatedRule(
        front = front,
        delong = delong,
        auc = auc,
        randomAucP = randomAucP,
        randomAucAdjustedP = randomAucAdjustedP,
        meta = meta,
        plots = plots
    )
}

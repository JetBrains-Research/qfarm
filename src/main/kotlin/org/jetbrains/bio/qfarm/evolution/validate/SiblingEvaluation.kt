package org.jetbrains.bio.qfarm.evolution.validate

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.bio.qfarm.datasetWithHeader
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
    /** The depth level's wall-clock time divided by its number of rules (a depth runs in parallel, #92). */
    val evolutionSeconds: Double = 0.0
)

/**
 * Evolves the rules of a whole depth level in parallel (issue #92): every parent of that depth is recorded already,
 * so the sibling groups need not wait for each other. Same work per rule as before (one parent's siblings
 * at a time); only the scheduling differs. [groups] maps each parent prefix to its children.
 */
internal fun evaluateLevel(
    groups: Map<List<Int>, List<DecodedRule>>,
    frontMap: Map<List<Int>, ScoredFront>,
    level1TestCount: Int
): Map<List<Int>, EvaluatedRule> {
    // parents first, serially: they exist already, this only fetches them (the plots read the parent's node)
    val parents = groups.keys.associateWith { prefix -> ensurePath(prefix); resolveParent(prefix, frontMap) }
    val all = groups.flatMap { (prefix, group) -> group.map { prefix to it } }
    if (all.size > 1) {
        println("\n$CYAN Re-evaluating ${all.size} rules of depth ${all.first().second.attrs.size} " +
                "(${groups.size} parent(s)) in parallel $RESET")
    }
    val startNano = System.nanoTime()
    val results = runBlocking {
        all.map { (prefix, decoded) ->
            async(Dispatchers.Default) { decoded.attrs to evaluateOne(decoded, parents.getValue(prefix), level1TestCount) }
        }.awaitAll()
    }
    val secondsPerRule = (System.nanoTime() - startNano) / 1_000_000_000.0 / all.size
    return results.associate { (attrs, rule) -> attrs to rule.copy(evolutionSeconds = secondsPerRule) }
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

    // reported AUC: the node's own scores (what its children compare against)
    val auc =
        if (isLevel1) {
            AUC.compute(datasetWithHeader.labels, front.scores)
        } else {
            delong?.auc2
        }

    // level 1: AUC of the random-baseline test (count score with --level1-score count)
    val testAuc =
        if (isLevel1 && org.jetbrains.bio.qfarm.params.finalFrontParams.level1Count) {
            AUC.compute(
                datasetWithHeader.labels,
                org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores(front.front)
            )
        } else if (isLevel1) auc else null

    val randomAucP =
        if (isLevel1) {
            RandomAucBaseline.requireReady()

            empiricalAucPValueGreater(
                observedAuc =
                    testAuc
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

    val meta =
        mapOf(
            "depth" to decoded.attrs.size,

            "deLong" to delong,

            "auc" to auc,
            "testAuc" to testAuc,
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

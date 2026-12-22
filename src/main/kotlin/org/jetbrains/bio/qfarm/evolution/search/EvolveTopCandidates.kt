package org.jetbrains.bio.qfarm.evolution.search

import org.jetbrains.bio.qfarm.params.CYAN
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.params.RED
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.util.readLHS
import org.jetbrains.bio.qfarm.statistics.delong.DeLong
import kotlinx.coroutines.*
import org.jetbrains.bio.qfarm.evaluation.random.RandomAucBaseline
import org.jetbrains.bio.qfarm.evaluation.random.bonferroniCorrect
import org.jetbrains.bio.qfarm.evaluation.random.empiricalAucPValueGreater
import org.jetbrains.bio.qfarm.evolution.EvolutionContext
import org.jetbrains.bio.qfarm.evolution.ScoredFront
import org.jetbrains.bio.qfarm.evolution.fullTopRange
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.statistics.delong.DeLongResult

data class CandidateAddition(
    val attr: Int,
    val front: ScoredFront,

    // depth > 1
    val deLong: DeLongResult? = null,

    /** AUC of the node's own scores (the --roc-score of the full evolution), at every depth. */
    val auc: Double? = null,

    // level 1: AUC the random-baseline test used (count score with --level1-score count)
    val testAuc: Double? = null,
    val randomAucP: Double? = null,
    val randomAucAdjustedP: Double? = null,
    val randomAucPass: Boolean? = null,

    /** The cheap phase's result for this addition (tree.jsonl node.cheap). */
    val cheap: CheapCandidate? = null
)

fun evaluateAllAdditions(
    prefix: List<Int>,
    searchAttributes: List<Int>,
    dataset: DatasetWithHeader = datasetWithHeader,
    cheap: Map<Int, CheapCandidate> = emptyMap()
): List<CandidateAddition> {

    val label = if (prefix.isEmpty()) "empty rule" else readLHS(prefix)

    println("\n${CYAN}🌿 Exploring ALL additions to $label ... $RESET")

    if (searchAttributes.isEmpty()) {
        println("$RED No attributes left to explore $RESET")
        return emptyList()
    }

    val isLevel1 = prefix.isEmpty()
    val nTests = searchAttributes.size

    if (isLevel1) {
        RandomAucBaseline.requireReady()
    }

    val parentScoredFront = EvolutionContext.frontStack.lastOrNull()

    val effectiveParent: ScoredFront? =
        if (!isLevel1 && parentScoredFront != null && !parentScoredFront.front.isEmpty) {
            parentScoredFront
        } else {
            null
        }

    val capturedParentFront = effectiveParent?.front

    val labels = dataset.labels

    val results = runBlocking {

        searchAttributes.map { attr ->

            async(Dispatchers.Default) {

                val candidateFront = fullTopRange(
                        attributes = prefix + attr,
                        parentFront = capturedParentFront,
                        parentEpochs = effectiveParent?.evolution?.ruleEpochs,
                        extraSeeds = if (org.jetbrains.bio.qfarm.params.cheapScanParams.seeds) cheap[attr]?.boxes ?: emptyList() else emptyList()
                    )

                if (isLevel1) {

                    // reported AUC: the node's own scores; the children compare against these
                    val auc = AUC.compute(labels, candidateFront.scores)
                    // --level1-score count: the level-1 test uses the count score (as its baseline does)
                    val testAuc = if (org.jetbrains.bio.qfarm.params.finalFrontParams.level1Count)
                        AUC.compute(labels, org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores(candidateFront.front))
                    else auc

                    val rawP = empiricalAucPValueGreater(
                        observedAuc = testAuc,
                        randomAucs = RandomAucBaseline.aucs
                    )

                    val adjustedP = bonferroniCorrect(
                        rawP = rawP,
                        nTests = nTests
                    )

                    CandidateAddition(
                        attr = attr,
                        front = candidateFront,
                        deLong = null,
                        auc = auc,
                        testAuc = testAuc,
                        randomAucP = rawP,
                        randomAucAdjustedP = adjustedP,
                        randomAucPass = adjustedP < hp.alphaThreshold,
                        cheap = cheap[attr]
                    )

                } else {

                    require(effectiveParent != null) {
                        "Non-level-1 candidate requires a parent front."
                    }

                    val delong = DeLong.compare(
                        labels,
                        effectiveParent.scores,
                        candidateFront.scores
                    )

                    CandidateAddition(
                        attr = attr,
                        front = candidateFront,
                        deLong = delong,
                        auc = delong.auc2,
                        cheap = cheap[attr]
                    )
                }
            }

        }.awaitAll()
    }

    // keep ordering for stable traversal; level 1 is ordered by the test AUC (as before)
    return results.sortedByDescending {
        it.testAuc ?: it.auc ?: Double.NEGATIVE_INFINITY
    }
}

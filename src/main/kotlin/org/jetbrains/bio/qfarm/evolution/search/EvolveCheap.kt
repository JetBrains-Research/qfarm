package org.jetbrains.bio.qfarm.evolution.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.bio.qfarm.GLOBAL_ENV
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.evaluation.scan.CheapScan
import org.jetbrains.bio.qfarm.evaluation.scan.ColumnOrders
import org.jetbrains.bio.qfarm.evaluation.scan.ParentRules
import org.jetbrains.bio.qfarm.evaluation.scan.ScanBox
import org.jetbrains.bio.qfarm.evolution.EvolutionContext
import org.jetbrains.bio.qfarm.evolution.cheapTopRange
import org.jetbrains.bio.qfarm.evolution.coverage.CheapEpochTotals
import org.jetbrains.bio.qfarm.evolution.coverage.EpochsSummary
import org.jetbrains.bio.qfarm.rightAttrIndex
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.params.PURPLE
import org.jetbrains.bio.qfarm.params.RED
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.cheapScanParams
import org.jetbrains.bio.qfarm.params.finalFrontParams
import org.jetbrains.bio.qfarm.params.multimodalityParams
import org.jetbrains.bio.qfarm.util.readLHS


/**
 * One candidate addition ranked by the cheap phase. [seconds] is the wall time of its cheap evolution or scan (they
 * run in parallel). With --cheap-phase scan, [boxes] are the scan's boxes over `prefix + attr` (seeds of the full
 * evolution); [epochs] are the cheap epochs of either phase.
 */
data class CheapCandidate(
    val attr: Int,
    val auc: Double,
    val seconds: Double? = null,
    val epochs: EpochsSummary? = null,
    val boxes: List<ScanBox> = emptyList(),
    val boxesEvaluated: Long? = null
)

/** Column orders of the dataset the scan runs on (built once per dataset, columns on first use). */
private object ScanOrders {
    private var data: List<DoubleArray>? = null
    private var orders: ColumnOrders? = null

    @Synchronized
    fun of(d: List<DoubleArray>): ColumnOrders {
        if (data !== d) { data = d; orders = ColumnOrders(d) }
        return orders!!
    }
}

/** Count and time of the cheap scans of the run (tree.jsonl summary.cheap_scans). */
object ScanTotals {
    private var scans = 0
    private var seconds = 0.0

    @Synchronized fun add(s: Double) { scans++; seconds += s }
    @Synchronized fun snapshot(): Pair<Int, Double> = scans to seconds
    @Synchronized fun reset() { scans = 0; seconds = 0.0 }
}

fun evaluateCheapAdditions(
    prefix: List<Int>,
    used: Set<Int>,
    dataset: DatasetWithHeader = datasetWithHeader
): List<CheapCandidate> {

    val searchAttributes =
        (0 until dataset.header.size)
            .filter { it != rightAttrIndex }
            .filter { it !in prefix }
            .filter { it !in used }

    if (searchAttributes.isEmpty()) {
        println("$RED No attributes left to explore $RESET")
        return emptyList()
    }

    if (!cheapScanParams.scan) {
        return runBlocking {
            searchAttributes.map { attr ->
                async(Dispatchers.Default) {

                    val front = cheapTopRange(prefix + attr)

                    val auc = AUC.compute(
                        dataset.labels,
                        front.scores,
                    )

                    CheapCandidate(attr, auc, seconds = front.evolution?.seconds, epochs = front.evolution?.epochs)
                }
            }.awaitAll()
        }
    }

    // --cheap-phase scan: the parent's rules are read once per node and shared by all candidates
    val env = GLOBAL_ENV
    val parent = ParentRules.of(EvolutionContext.frontStack.lastOrNull(), env)
    val scanner = CheapScan(env, ScanOrders.of(env.datasetWithHeader.data), cheapScanParams, multimodalityParams, finalFrontParams)
    val t0 = System.nanoTime()
    val result = runBlocking {
        searchAttributes.map { attr ->
            async(Dispatchers.Default) {
                val r = scanner.scan(prefix + attr, parent)
                ScanTotals.add(r.seconds)
                CheapEpochTotals.add(r.epochs)
                CheapCandidate(attr, r.auc, seconds = r.seconds, epochs = r.epochs, boxes = r.boxes, boxesEvaluated = r.boxesEvaluated)
            }
        }.awaitAll()
    }
    val second = result.count { it.epochs?.epochsKept?.let { k -> k > 1 } == true }
    println("$PURPLE ⚡ CHEAP SCAN ${if (prefix.isEmpty()) "ROOT" else readLHS(prefix)} + ${result.size} candidates: " +
            "${"%.2f".format((System.nanoTime() - t0) / 1e9)} s, $second with a kept second epoch $RESET")
    return result
}

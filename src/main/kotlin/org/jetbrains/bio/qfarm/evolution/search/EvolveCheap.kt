package org.jetbrains.bio.qfarm.evolution.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.evolution.cheapTopRange
import org.jetbrains.bio.qfarm.rightAttrIndex
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.params.RED
import org.jetbrains.bio.qfarm.params.RESET


data class CheapCandidate(
    val attr: Int,
    val auc: Double,
    /** Epochs the cheap evolution ran (1 without --multimodality-cheap). */
    val epochs: Int = 1
)

/** Cheap candidates of every expanded prefix and which were selected for a full evolution (written to tree.jsonl). */
object CheapLog {
    private val byPrefix = LinkedHashMap<List<Int>, List<Pair<CheapCandidate, Boolean>>>()

    @Synchronized
    fun record(prefix: List<Int>, cheap: List<CheapCandidate>, selected: List<Int>) {
        byPrefix[prefix] = cheap.sortedByDescending { it.auc }.map { it to (it.attr in selected) }
    }

    @Synchronized
    fun of(prefix: List<Int>): List<Pair<CheapCandidate, Boolean>>? = byPrefix[prefix]

    @Synchronized
    fun reset() = byPrefix.clear()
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

    return runBlocking {
        searchAttributes.map { attr ->
            async(Dispatchers.Default) {

                val front = cheapTopRange(prefix + attr)

                val auc = AUC.compute(
                    dataset.labels,
                    front.scores,
                )

                CheapCandidate(attr, auc, front.evolution?.epochs?.epochsRun ?: 1)
            }
        }.awaitAll()
    }
}

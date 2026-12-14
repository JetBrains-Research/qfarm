package org.jetbrains.bio.qfarm.evolution.dedupe

import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.DedupeKey
import org.jetbrains.bio.qfarm.params.DedupeParams
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DedupeTest {

    private val env: EvolutionEnvironment = run {
        val r = Random(4)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0) }
        val labels = IntArray(n) { i -> if (r.nextDouble() < 0.05 + 0.5 * data[i][0] * data[i][1]) 1 else 0 }
        val ds = DatasetWithHeader(listOf("a", "b", "y"), data, labels)
        val sorted = computeSortedColumns(data)
        EvolutionEnvironment(ds, ds.header, sorted, computeBoundsFromSorted(sorted), SortedColumnsPercentileProvider(sorted),
            detectDiscreteColumns(sorted), rightAttrIndex = 2)
    }

    private fun evolve(): EvolutionRun {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, listOf(0, 1), env.bounds, env.discreteInfo, leafSize = 32)
        return oracle.use {
            runEvolution(fixedAttributes = listOf(0, 1), popSize = 120, generationCount = 120, parentFront = null, env = env,
                oracle = it, evolutionSeed = 9, phase = EvolutionPhase.FULL, stop = StopCriterionParams(),
                multimodality = MultimodalityParams(maxEpochs = 1))
        }
    }

    private val base by lazy { evolve() }

    @Test
    fun `ROWS removes a copied rule, OFF keeps it`() {
        val front = base.front.append(base.front[0])
        val kept = dedupeFront(front, null, DedupeParams(key = DedupeKey.ROWS), env)
        assertTrue(kept.size < front.size(), "ROWS removes the copy")
        assertEquals(kept.size, dedupeFront(ISeq.of(kept.map { front[it] }), null, DedupeParams(key = DedupeKey.ROWS), env).size, "idempotent")
        assertEquals(front.size(), dedupeFront(front, null, DedupeParams(key = DedupeKey.OFF), env).size)
        assertTrue(dedupeFront(front, null, DedupeParams(), env).size < front.size(), "the default is ROWS")
    }

    @Test
    fun `the earliest epoch is kept among duplicates`() {
        // rules with distinct covered rows, then a copy of the first one
        val distinct = dedupeFront(base.front, null, DedupeParams(key = DedupeKey.ROWS), env).map { base.front[it] }
        val front = ISeq.of(distinct).append(distinct[0])
        val epochs = IntArray(front.size()) { 1 }.also { it[0] = 2 }       // the original is epoch 2, its copy epoch 1
        val kept = dedupeFront(front, epochs, DedupeParams(key = DedupeKey.ROWS), env)
        assertTrue(front.size() - 1 in kept.toList() && 0 !in kept.toList())
    }
}

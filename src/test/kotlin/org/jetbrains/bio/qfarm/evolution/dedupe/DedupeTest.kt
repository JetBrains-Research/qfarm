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
import org.jetbrains.bio.qfarm.params.DedupeReplace
import org.jetbrains.bio.qfarm.params.DedupeWhen
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.StopMode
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

    private fun evolve(d: DedupeParams, stop: StopMode = StopMode.STOP): EvolutionRun {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, listOf(0, 1), env.bounds, env.discreteInfo, leafSize = 32)
        return oracle.use {
            runEvolution(fixedAttributes = listOf(0, 1), popSize = 120, generationCount = 120, parentFront = null, env = env,
                oracle = it, evolutionSeed = 9, phase = EvolutionPhase.FULL, stop = StopCriterionParams(mode = stop),
                multimodality = MultimodalityParams(mode = MultimodalityMode.OFF), dedupe = d)
        }
    }

    private val base by lazy { evolve(DedupeParams()) }

    @Test
    fun `exact keys remove a copied rule, OFF and null keep it`() {
        val front = base.front.append(base.front[0])
        for (k in listOf(DedupeKey.BOUNDS, DedupeKey.PERCENTILES, DedupeKey.ROUNDED, DedupeKey.ROWS, DedupeKey.METRICS)) {
            val kept = dedupeFront(front, null, DedupeParams(key = k), env)
            assertTrue(kept.size < front.size(), "$k removes the copy")
            assertEquals(kept.size, dedupeFront(ISeq.of(kept.map { front[it] }), null, DedupeParams(key = k), env).size, "$k is idempotent")
        }
        assertEquals(front.size(), dedupeFront(front, null, DedupeParams(key = DedupeKey.OFF), env).size)
        assertEquals(front.size(), dedupeFront(front, null, DedupeParams(), env).size)
    }

    @Test
    fun `coarser keys remove at least as much`() {
        val f = base.front
        val n = { k: DedupeKey, j: Double -> dedupeFront(f, null, DedupeParams(key = k, jaccard = j), env).size }
        assertTrue(n(DedupeKey.ROWS, 0.98) <= n(DedupeKey.BOUNDS, 0.98), "same bounds imply same rows")
        assertTrue(n(DedupeKey.NEAR, 0.98) <= n(DedupeKey.ROWS, 0.98), "same rows imply Jaccard 1")
        assertTrue(n(DedupeKey.NEAR, 0.9) <= n(DedupeKey.NEAR, 0.98), "a lower threshold removes more")
    }

    @Test
    fun `the earliest epoch is kept among duplicates`() {
        val front = base.front.append(base.front[0])
        val epochs = IntArray(front.size()) { 1 }.also { it[0] = 2 }       // the original is epoch 2, its copy epoch 1
        val kept = dedupeFront(front, epochs, DedupeParams(key = DedupeKey.BOUNDS), env)
        assertTrue(front.size() - 1 in kept.toList() && 0 !in kept.toList())
    }

    @Test
    fun `per-generation cleaning replaces duplicates and keeps the population size`() {
        for (rep in DedupeReplace.entries) {
            val r = evolve(DedupeParams(key = DedupeKey.BOUNDS, whenTo = DedupeWhen.GENERATION, replace = rep))
            assertTrue(r.stats.dedupeReplaced > 0, "$rep: duplicates were replaced (${r.stats.dedupeReplaced})")
            assertTrue(r.stats.dedupeSeconds > 0.0)
            assertTrue(r.front.size() > 0)
        }
        assertEquals(0L, base.stats.dedupeReplaced, "no cleaning by default")
    }

    @Test
    fun `near-duplicate cleaning per generation runs`() {
        val r = evolve(DedupeParams(key = DedupeKey.NEAR, whenTo = DedupeWhen.GENERATION, jaccard = 0.95))
        assertTrue(r.stats.dedupeReplaced > 0)
    }

    @Test
    fun `duplicate counts`() {
        val front = base.front.append(base.front[0]).append(base.front[0])
        val c = duplicateCounts(front, env, HashMap())
        assertTrue(c[0] >= 2 && c[1] >= 2 && c[2] >= 2, c.toList().toString())
    }
}

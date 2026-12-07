package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.HighDimTest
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Nodes with 3 or more attributes: a, b, c are noise, x has positives at both ends. The parent covers (a, b);
 * the child adds x. SKIP keeps the old behaviour (no test above 3 attributes), COARSE and PROJECTED test at any depth.
 */
class HighDimTestTest {

    private val env: EvolutionEnvironment = run {
        val r = Random(3)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), r.nextDouble(), r.nextDouble(), 0.0) }
        val labels = IntArray(n) { i ->
            val x = data[i][2]
            if (r.nextDouble() < (if (x < 0.2 || x > 0.8) 0.5 else 0.08)) 1 else 0
        }
        val ds = DatasetWithHeader(listOf("a", "b", "x", "c", "y"), data, labels)
        val sorted = computeSortedColumns(data)
        EvolutionEnvironment(ds, ds.header, sorted, computeBoundsFromSorted(sorted), SortedColumnsPercentileProvider(sorted),
            detectDiscreteColumns(sorted), rightAttrIndex = 4)
    }

    private fun evolve(attrs: List<Int>, mm: MultimodalityParams, parent: EvolutionRun? = null, seed: Long = 21): EvolutionRun {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, attrs, env.bounds, env.discreteInfo, leafSize = 32)
        return oracle.use {
            runEvolution(fixedAttributes = attrs, popSize = 150, generationCount = 300, parentFront = parent?.front, env = env,
                oracle = it, evolutionSeed = seed, phase = EvolutionPhase.FULL, stop = StopCriterionParams(mode = StopMode.STOP), multimodality = mm)
        }
    }

    private val parent by lazy { evolve(listOf(0, 1), MultimodalityParams(mode = MultimodalityMode.OFF)) }

    @Test
    fun `fromColumns gives equal-count bins and keeps ties together`() {
        val col = DoubleArray(100) { it.toDouble() }
        val ties = DoubleArray(100) { if (it < 50) 0.0 else it.toDouble() }
        val g = PercentileGrid.fromColumns(listOf(col, ties), 4)
        val counts = IntArray(4); for (r in 0 until 100) counts[g.bin[r * 2]]++
        assertTrue(counts.all { it == 25 }, "equal-count bins: ${counts.toList()}")
        val tiedBins = (0 until 50).map { g.bin[it * 2 + 1] }.toSet()
        assertEquals(1, tiedBins.size, "equal values share a bin")
    }

    @Test
    fun `SKIP tests 3 attributes on the normal grid and skips 4`() {
        val three = assertNotNull(evolve(listOf(0, 1, 2), MultimodalityParams(mode = MultimodalityMode.LOG_ONLY), parent).stats.epochs)
        assertEquals("grid", three.tests.first().result.space)
        val four = assertNotNull(evolve(listOf(0, 1, 3, 2), MultimodalityParams(mode = MultimodalityMode.LOG_ONLY), parent).stats.epochs)
        assertTrue(four.tests.first().result.skipped != null, "4 attributes are skipped under SKIP")
    }

    @Test
    fun `COARSE tests 4 attributes on a coarse grid without neighbour windows`() {
        val mm = MultimodalityParams(mode = MultimodalityMode.EPOCHS, highDimTest = HighDimTest.COARSE)
        val s = assertNotNull(evolve(listOf(0, 1, 3, 2), mm, parent).stats.epochs)
        val t = s.tests.first().result
        assertEquals("coarse grid", t.space)
        assertEquals(PercentileGrid.bins(3000, 4, mm.coarseRowsPerCell, mm.coarseMinBins, mm.maxBins), t.bins)
        assertTrue(t.skipped == null, "4 attributes are tested: $t")
        // power is the subject of the Friedman study: on 3,000 rows the uncovered end of x is split over the
        // 27 noise cells of its slab, so only check that the test sees an excess there
        assertTrue(t.observed > 0.0 && t.regions > 0, "the coarse grid should see some excess at the uncovered end: $t")
    }

    @Test
    fun `PROJECTED tests in new attribute x parent prediction and returns a box on the node's attributes`() {
        val mm = MultimodalityParams(mode = MultimodalityMode.EPOCHS, highDimTest = HighDimTest.PROJECTED)
        val run = evolve(listOf(0, 1, 3, 2), mm, parent)
        val s = assertNotNull(run.stats.epochs)
        val t = s.tests.first().result
        assertEquals("projected", t.space)
        assertTrue(t.go, "projected test should find the uncovered end of x: $t")
        val box = assertNotNull(t.box)
        assertEquals(4, box.size, "one range per node attribute")
        val (lo, hi) = box[3]                               // x is the new (last) attribute
        assertTrue(lo >= 0.5 || hi <= 0.5, "the box on x should sit at one end: $lo to $hi")
        assertTrue(s.epochsKept >= 2, "the extra epoch should be kept: ${s.epochs}")
    }
}

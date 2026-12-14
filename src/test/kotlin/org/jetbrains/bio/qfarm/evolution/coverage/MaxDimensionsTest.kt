package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Nodes with 3 or more attributes: a, b, c are noise, x has positives at both ends. The coverage test runs on the
 * normal grid up to MultimodalityParams.maxDimensions (3) attributes and is skipped above.
 */
class MaxDimensionsTest {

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
                oracle = it, evolutionSeed = seed, phase = EvolutionPhase.FULL, stop = StopCriterionParams(), multimodality = mm)
        }
    }

    private val parent by lazy { evolve(listOf(0, 1), MultimodalityParams(maxEpochs = 1)) }

    @Test
    fun `3 attributes are tested on the normal grid and 4 are skipped`() {
        val mm = MultimodalityParams(maxEpochs = 1)
        val three = assertNotNull(evolve(listOf(0, 1, 2), mm, parent).stats.epochs).tests.first().result
        assertNull(three.skipped, "3 attributes are tested: $three")
        val four = assertNotNull(evolve(listOf(0, 1, 3, 2), mm, parent).stats.epochs).tests.first().result
        assertTrue(four.skipped != null, "4 attributes are skipped: $four")
    }
}

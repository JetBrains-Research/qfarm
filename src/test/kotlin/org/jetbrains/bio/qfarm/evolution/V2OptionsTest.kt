package org.jetbrains.bio.qfarm.evolution

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.selection.fittedScoresOfRowSets
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.StopMode
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import java.util.BitSet
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Options of the v2 bundle that are not covered elsewhere: cheap epochs, fitted scores of row sets (random baseline). */
class V2OptionsTest {

    private val env: EvolutionEnvironment = run {
        val r = Random(3)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0) }
        val labels = IntArray(n) { i -> val x = data[i][0]; if (r.nextDouble() < (if (x < 0.2 || x > 0.8) 0.5 else 0.08)) 1 else 0 }
        val ds = DatasetWithHeader(listOf("x", "a", "y"), data, labels)
        val sorted = computeSortedColumns(data)
        EvolutionEnvironment(ds, ds.header, sorted, computeBoundsFromSorted(sorted), SortedColumnsPercentileProvider(sorted),
            detectDiscreteColumns(sorted), rightAttrIndex = 2)
    }

    private fun cheap(mm: MultimodalityParams): EvolutionRun {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, listOf(0), env.bounds, env.discreteInfo, leafSize = 32)
        return oracle.use {
            runEvolution(fixedAttributes = listOf(0), popSize = 150, generationCount = 150, parentFront = null, env = env,
                oracle = it, evolutionSeed = 11, phase = EvolutionPhase.CHEAP, stop = StopCriterionParams(mode = StopMode.STOP),
                multimodality = mm)
        }
    }

    @Test
    fun `cheap evolutions run epochs only when asked, at most cheapMaxEpochs`() {
        assertNull(cheap(MultimodalityParams(mode = MultimodalityMode.EPOCHS)).stats.epochs, "no epochs in cheap evolutions by default")
        val s = assertNotNull(cheap(MultimodalityParams(mode = MultimodalityMode.EPOCHS, cheap = true, cheapMaxEpochs = 2)).stats.epochs)
        assertTrue(s.epochsRun in 1..2, "capped at 2: ${s.epochsRun}")
    }

    @Test
    fun `fitted scores of row sets are non-negative, rank the enriched sets first`() {
        val r = Random(1)
        val n = 2000
        val labels = IntArray(n) { if (it < 400 && r.nextDouble() < 0.6 || r.nextDouble() < 0.1) 1 else 0 }
        val sets = listOf(BitSet(n).apply { set(0, 400) }, BitSet(n).apply { set(0, 1000) }, BitSet(n).apply { set(1500, 2000) })
        val s = fittedScoresOfRowSets(sets, labels, 1e-3)
        assertEquals(n, s.size)
        assertTrue(s.all { it >= 0.0 })
        assertTrue(s[0] > s[700] && s[700] >= s[1200], "rows of the enriched set score highest")
        assertTrue(AUC.compute(labels, s) > 0.6)
    }
}

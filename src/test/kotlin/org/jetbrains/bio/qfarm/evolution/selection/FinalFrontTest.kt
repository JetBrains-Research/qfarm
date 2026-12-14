package org.jetbrains.bio.qfarm.evolution.selection

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import java.util.BitSet
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FinalFrontTest {

    // ------------------------------------------------------------------ pieces

    /** Nested rules on x: [0, t] for several t; positives are frequent near 0. */
    private fun nested(n: Int = 2000, seed: Int = 1): Pair<RuleRows, IntArray> {
        val r = Random(seed)
        val x = DoubleArray(n) { r.nextDouble() }
        val labels = IntArray(n) { if (r.nextDouble() < 0.6 * (1 - x[it]) * (1 - x[it])) 1 else 0 }
        val cuts = (1..30).map { it / 30.0 }
        val rows = cuts.map { t -> BitSet(n).also { b -> for (i in 0 until n) if (x[i] <= t) b.set(i) } }
        val support = IntArray(rows.size) { rows[it].cardinality() }
        val pos = IntArray(rows.size) { j -> (0 until n).count { rows[j][it] && labels[it] == 1 } }
        return RuleRows(rows, support, pos) to labels
    }

    @Test
    fun `fitted weights are non-negative and the fit converges`() {
        val (rr, labels) = nested()
        val w = fitWeights(rr, IntArray(rr.size) { it }, labels)
        assertTrue(w.weights.all { it >= 0.0 })
        assertTrue(w.converged, "the fit reaches its optimum (kkt ${w.kkt})")
    }

    @Test
    fun `gain score is the confidence of the most specific covering rule`() {
        val (rr, labels) = nested()
        val s = gainScores(rr, labels)
        for (i in 0 until labels.size step 97) {
            val j = (0 until rr.size).filter { rr.rows[it][i] }.minByOrNull { rr.support[it] }
            val expected = if (j == null) labels.sum().toDouble() / labels.size else rr.positives[j].toDouble() / rr.support[j]
            assertEquals(expected, s[i], 1e-12)
        }
    }

    // ------------------------------------------------------------------ on an evolved front with two epochs

    private val env: EvolutionEnvironment = run {
        val r = Random(3)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0) }
        val labels = IntArray(n) { i ->
            val x = data[i][0]
            if (r.nextDouble() < (if (x < 0.2 || x > 0.8) 0.5 else 0.08)) 1 else 0
        }
        val ds = DatasetWithHeader(listOf("x", "a", "y"), data, labels)
        val sorted = computeSortedColumns(data)
        EvolutionEnvironment(ds, ds.header, sorted, computeBoundsFromSorted(sorted), SortedColumnsPercentileProvider(sorted),
            detectDiscreteColumns(sorted), rightAttrIndex = 2)
    }

    private val run: EvolutionRun by lazy {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, listOf(0), env.bounds, env.discreteInfo, leafSize = 32)
        oracle.use {
            runEvolution(fixedAttributes = listOf(0), popSize = 150, generationCount = 300, parentFront = null, env = env,
                oracle = it, evolutionSeed = 11, phase = EvolutionPhase.FULL, stop = StopCriterionParams(),
                multimodality = MultimodalityParams())
        }
    }

    @Test
    fun `COUNT gives no weights and scores by the number of covering rules`() {
        val s = selectFinalFront(run.front, FinalFrontParams(score = RocScore.COUNT), env)
        assertTrue(s.weights == null)
        assertContentEquals(computeFrontScores(run.front, env), finalScores(run.front, FinalFrontParams(score = RocScore.COUNT), env = env))
    }

    @Test
    fun `FITTED gives every rule of both epochs a converged non-negative weight`() {
        val p = FinalFrontParams(score = RocScore.FITTED)
        val s = selectFinalFront(run.front, p, env)
        val w = s.weights!!
        assertEquals(run.front.size(), w.size)
        assertTrue(w.all { it >= 0.0 })
        assertEquals(true, s.fitConverged)
        // the scores from the stored weights equal a refit
        assertContentEquals(finalScores(run.front, p, env = env), finalScores(run.front, p, weights = w, env = env))
    }
}

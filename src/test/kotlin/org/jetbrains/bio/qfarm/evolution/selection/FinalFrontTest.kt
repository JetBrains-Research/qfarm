package org.jetbrains.bio.qfarm.evolution.selection

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.EpochSplit
import org.jetbrains.bio.qfarm.params.FinalFrontMode
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.FinalKRule
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.StopMode
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import java.util.BitSet
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FinalFrontTest {

    // ------------------------------------------------------------------ pieces

    @Test
    fun `hypervolume subset equals brute force`() {
        val r = Random(5)
        repeat(30) {
            val m = 4 + r.nextInt(7)
            // a Pareto set: support up, confidence down
            val x = DoubleArray(m) { (it + 1) / (m + 1.0) + r.nextDouble() * 0.01 }
            val y = DoubleArray(m) { 0.9 - it * 0.6 / m - r.nextDouble() * 0.02 }
            val base = 0.2
            val k = 1 + r.nextInt(m - 1)
            fun hv(s: List<Int>): Double {
                val o = s.sortedBy { x[it] }
                var prev = 0.0; var a = 0.0
                for (i in o) { a += (x[i] - prev) * maxOf(y[i] - base, 0.0); prev = x[i] }
                return a
            }
            val best = subsets(m, k).maxOf { hv(it) }
            val got = hypervolumeSubset(x, y, k, base)
            assertEquals(k, got.size)
            assertEquals(best, hv(got.toList()), 1e-12)
        }
    }

    private fun subsets(m: Int, k: Int): List<List<Int>> =
        if (k == 0) listOf(emptyList()) else (k - 1 until m).flatMap { last -> subsets(last, k - 1).map { it + last } }

    @Test
    fun `quota split respects the total, the caps and the minimum`() {
        assertContentEquals(intArrayOf(3, 2), splitQuota(10, intArrayOf(3, 2), doubleArrayOf(1.0, 1.0)))
        val q = splitQuota(10, intArrayOf(30, 5, 1), doubleArrayOf(30.0, 5.0, 1.0))
        assertEquals(10, q.sum()); assertEquals(1, q[2]); assertTrue(q[1] >= 2)
        val e = splitQuota(10, intArrayOf(30, 30), doubleArrayOf(1.0, 1.0))
        assertContentEquals(intArrayOf(5, 5), e)
        val g = splitQuota(12, intArrayOf(30, 30), doubleArrayOf(0.2, 0.001))
        assertEquals(12, g.sum()); assertEquals(2, g[1])
    }

    /** Nested rules on x: [0, t] for several t; positives are frequent near 0. */
    private fun nested(n: Int = 2000, seed: Int = 1): Pair<RuleRows, IntArray> {
        val r = Random(seed)
        val x = DoubleArray(n) { r.nextDouble() }
        val labels = IntArray(n) { if (r.nextDouble() < 0.6 * (1 - x[it]) * (1 - x[it])) 1 else 0 }
        val cuts = (1..30).map { it / 30.0 }
        val rows = cuts.map { t -> BitSet(n).also { b -> for (i in 0 until n) if (x[i] <= t) b.set(i) } }
        val support = IntArray(rows.size) { rows[it].cardinality() }
        val pos = IntArray(rows.size) { j -> (0 until n).count { rows[j][it] && labels[it] == 1 } }
        return RuleRows(rows, support, pos, IntArray(rows.size) { 1 }) to labels
    }

    @Test
    fun `non-negative lasso keeps K rules with weights at least zero`() {
        val (rr, labels) = nested()
        val path = lassoToK(rr, IntArray(rr.size) { it }, IntArray(0), labels, 6, alpha = 0.95, nonNegative = true)
        assertTrue(path.chosen.size in 4..6, "about K rules: ${path.chosen.toList()}")
        val w = fitWeights(rr, path.chosen, labels, nonNegative = true)
        assertTrue(w.weights.all { it >= 0.0 })
    }

    @Test
    fun `protected rules are always kept`() {
        val (rr, labels) = nested()
        val protect = intArrayOf(0)                          // the most specific rule
        val path = lassoToK(rr, IntArray(rr.size) { it }, protect, labels, 4, alpha = 0.95, nonNegative = true)
        assertTrue(0 in path.chosen.toList())
    }

    @Test
    fun `gain score is the confidence of the most specific covering rule`() {
        val (rr, labels) = nested()
        val s = gainScores(rr, labels)
        for (i in 0 until labels.size step 97) {
            val j = (0 until rr.size).filter { rr.rows[it][i] }.minByOrNull { rr.support[it] }
            val expected = if (j == null) labels.sum().toDouble() / labels.size else rr.confidence(j)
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
                oracle = it, evolutionSeed = 11, phase = EvolutionPhase.FULL, stop = StopCriterionParams(mode = StopMode.STOP),
                multimodality = MultimodalityParams(mode = MultimodalityMode.EPOCHS))
        }
    }

    @Test
    fun `ALL with COUNT reports every rule and scores as before`() {
        val s = selectFinalFront(run.front, run.stats.ruleEpochs, 150, FinalFrontParams(), env)
        assertEquals(run.front.size(), s.front.size())
        assertContentEquals(computeFrontScores(run.front, env), finalScores(s.front, FinalFrontParams(), env = env))
    }

    @Test
    fun `THIN keeps K rules and both epochs`() {
        val epochs = assertNotNull(run.stats.ruleEpochs)
        assertTrue(epochs.max() >= 2, "the test needs a second epoch: ${epochs.toList()}")
        for (split in EpochSplit.entries) {
            val p = FinalFrontParams(mode = FinalFrontMode.THIN, k = 8, split = split)
            val s = selectFinalFront(run.front, epochs, 150, p, env)
            assertTrue(s.front.size() <= 8, "$split: ${s.front.size()} rules")
            assertEquals(run.front.size(), s.front.size() + s.dropped.size())
            val e = assertNotNull(s.epochs)
            assertTrue(1 in e && e.any { it >= 2 }, "$split keeps rules of both epochs: ${e.toList()}")
        }
    }

    @Test
    fun `THIN with protection keeps the best Wilson lower bound rule of each epoch`() {
        val epochs = assertNotNull(run.stats.ruleEpochs)
        val all = selectFinalFront(run.front, epochs, 150, FinalFrontParams(mode = FinalFrontMode.THIN, k = 3, split = EpochSplit.EQUAL), env)
        val rr = RuleRows.of(run.front, env)
        val lb = { i: Int -> org.jetbrains.bio.qfarm.evolution.coverage.wilsonLower(rr.positives[i].toDouble(), rr.support[i].toDouble(), 1.645) }
        val best = (0 until run.front.size()).filter { epochs[it] == 1 }.maxBy(lb)
        val p = FinalFrontParams(mode = FinalFrontMode.THIN, k = 3, split = EpochSplit.EQUAL, thinProtect = 1)
        val s = selectFinalFront(run.front, epochs, 150, p, env)
        val reported = s.front.toList().map { RuleRows.of(io.jenetics.util.ISeq.of(it), env).rows[0] }.toSet()
        assertTrue(rr.rows[best] in reported, "best-LB rule of epoch 1 kept")
        assertEquals(all.front.size(), s.front.size(), "same number of rules")
    }

    @Test
    fun `LASSO keeps about K rules, non-negative weights, the top rule of each epoch`() {
        val epochs = assertNotNull(run.stats.ruleEpochs)
        val p = FinalFrontParams(mode = FinalFrontMode.LASSO, k = 8, score = RocScore.FITTED, protectTop = 1)
        val s = selectFinalFront(run.front, epochs, 150, p, env)
        assertTrue(s.front.size() in 2..8, "${s.front.size()} rules")
        val w = assertNotNull(s.weights)
        assertTrue(w.all { it >= 0.0 })
        val e = assertNotNull(s.epochs)
        assertTrue(1 in e && e.any { it >= 2 }, "protected rules of both epochs: ${e.toList()}")
        val scores = finalScores(s.front, p, s.weights, env)
        assertEquals(env.datasetWithHeader.labels.size, scores.size)
    }

    @Test
    fun `adaptive K`() {
        assertEquals(10, FinalFrontParams(kRule = FinalKRule.FRONT, kFrontFraction = 0.25).kFor(40, 300, 1000))
        assertEquals(24, FinalFrontParams(kRule = FinalKRule.POPULATION).kFor(40, 300, 1000))
        assertEquals(18, FinalFrontParams(kRule = FinalKRule.ROWS).kFor(40, 300, 2000))
        assertEquals(2, FinalFrontParams(kRule = FinalKRule.FRONT).kFor(1, 300, 1000))
    }
}

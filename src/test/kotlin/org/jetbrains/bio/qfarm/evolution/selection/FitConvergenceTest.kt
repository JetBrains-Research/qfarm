package org.jetbrains.bio.qfarm.evolution.selection

import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.BitSet
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The NHANES age case: nested rules "age a..85", one rule "age 18..83" that covers ~99% of the rows (it moves together
 * with the intercept), and a small group aged 84-85 with a very high rate. Coordinate descent alone could stop with a
 * large weight on "18..83" and the oldest rows scored lowest; the fit must reach the optimum.
 */
class FitConvergenceTest {

    private val n = 23000
    private val r = Random(7)
    private val age = IntArray(n) { val u = r.nextDouble(); if (u < 0.045) 80 else if (u < 0.056) (84 + r.nextInt(2)) else 18 + r.nextInt(66) }
    private val labels = IntArray(n) { i ->
        val a = age[i]; val p = if (a >= 84) 0.44 else minOf(0.35, 0.003 * exp(0.07 * (a - 18)))
        if (r.nextDouble() < p) 1 else 0
    }

    private fun rows(lo: Int, hi: Int) = BitSet(n).apply { for (i in 0 until n) if (age[i] in lo..hi) set(i) }

    private val rr: RuleRows = run {
        val sets = (19..83).map { rows(it, 85) } + listOf(rows(18, 83), rows(85, 85))
        val support = IntArray(sets.size) { sets[it].cardinality() }
        val positives = IntArray(sets.size) { j -> (0 until n).count { sets[j][it] && labels[it] == 1 } }
        RuleRows(sets, support, positives, IntArray(sets.size) { 1 })
    }

    @Test
    fun `the fit converges and ranks the oldest group at the top`() {
        val all = IntArray(rr.size) { it }
        val fit = fitWeights(rr, all, labels, nonNegative = true, ridge = 1e-3)
        assertTrue(fit.converged, "converged (kkt ${fit.kkt})")
        assertTrue(fit.weights.all { it >= 0.0 })
        val s = DoubleArray(n); val c = DoubleArray(n)
        for (k in all.indices) { var i = rr.rows[k].nextSetBit(0); while (i >= 0) { s[i] += fit.weights[k]; c[i] += 1.0; i = rr.rows[k].nextSetBit(i + 1) } }
        val aucFit = AUC.compute(labels, s); val aucCount = AUC.compute(labels, c)
        assertTrue(aucFit >= aucCount - 0.002, "fitted AUC $aucFit vs count $aucCount")
        val oldMean = (0 until n).filter { age[it] >= 84 }.map { s[it] }.average()
        val share = s.count { it < oldMean }.toDouble() / n
        assertTrue(share > 0.95, "the 84-85 group must be near the top: $share")
        val w1883 = fit.weights[rr.size - 2]
        assertTrue(w1883 < 0.5, "the near-constant rule must not carry a large weight: $w1883")
    }

    @Test
    fun `the safety check falls back to count when a fit ranks worse`() {
        // a deliberately bad start cannot reach checkedFit's result, but checkedFit must never rank worse than count by more than the gap
        val fit = checkedFit(rr, IntArray(rr.size) { it }, labels, nonNegative = true, FinalFrontParams(fitRidge = 1e-3))
        val s = DoubleArray(n); val c = DoubleArray(n)
        for (k in 0 until rr.size) { var i = rr.rows[k].nextSetBit(0); while (i >= 0) { s[i] += fit.weights[k]; c[i] += 1.0; i = rr.rows[k].nextSetBit(i + 1) } }
        assertTrue(AUC.compute(labels, s) >= AUC.compute(labels, c) - 0.005)
    }
}

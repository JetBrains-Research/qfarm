package org.jetbrains.bio.qfarm.evolution.coverage

import io.jenetics.Genotype
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import java.util.BitSet
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * Covered rows computed once per rule (issue #29): the new computation equals the former coveredRows (kept below
 * verbatim, boxed bounds) on random rules, including values within 1e-6 of a bound; the cache returns the same set
 * for the same rule and keeps datasets apart.
 */
class CoveredRowsCacheTest {

    private val nAttr = 4
    private val cfg = RuleInitConfig(rightAttrIndex = nAttr - 1, bounds = Array(nAttr) { doubleArrayOf(0.0, 1.0) }, percentile = { _, p -> p })

    @AfterTest
    fun restore() = CoveredRowsCache.reset()

    /** The former coveredRows, verbatim. */
    private fun oldCoveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet {
        val lhs = genotype[0] as RuleSideChromosome
        val idx = ArrayList<Int>(); val lo = ArrayList<Double>(); val hi = ArrayList<Double>()
        for (i in 0 until lhs.length()) {
            val g = lhs[i]
            if (!g.isDefault) { idx += g.attributeIndex; lo += g.lowerBound; hi += g.upperBound }
        }
        val eps = 1e-6
        val out = BitSet(data.size)
        for (r in data.indices) {
            val row = data[r]
            var inside = true
            for (j in idx.indices) {
                val v = row[idx[j]]
                if (v < lo[j] - eps || v > hi[j] + eps) { inside = false; break }
            }
            if (inside) out.set(r)
        }
        return out
    }

    private fun data(n: Int, r: Random, ties: Boolean) =
        List(n) { DoubleArray(nAttr) { j -> if (j == 3) 0.0 else if (ties) r.nextInt(11) * 0.1 else r.nextDouble() } }

    private fun genotype(r: Random, values: List<DoubleArray>): Genotype<AttributeGene> {
        val attrs = (0 until 3).shuffled(r).take(1 + r.nextInt(3))
        val genes = attrs.map { a ->
            val x = r.nextDouble(); val y = r.nextDouble()
            // bounds anywhere, on a data value, or a data value moved by less / more than the 1e-6 widening
            val v = values[r.nextInt(values.size)][a]
            val (lo, hi) = when (r.nextInt(6)) {
                0 -> 0.0 to 1.0; 1 -> min(x, y) to max(x, y); 2 -> v to min(1.0, v + 0.3)
                3 -> min(1.0, v + 5e-7) to 1.0; 4 -> min(1.0, v + 2e-6) to 1.0; else -> 0.0 to max(0.0, v - 5e-7)
            }
            AttributeGene(a, lo, hi, 0.0, 1.0, lo, hi, cfg)
        }
        return Genotype.of(RuleSideChromosome(ISeq.of(genes), cfg))
    }

    @Test
    fun sameRowsAsTheFormerCodeAndOncePerRule() {
        var rules = 0
        for (n in listOf(50, 1000, 10_000)) for (ties in listOf(false, true)) {
            val r = Random(n + if (ties) 1 else 0)
            val d = data(n, r, ties)
            val other = data(n, Random(n + 99), ties)
            repeat(2000) {
                val gt = genotype(r, d)
                val want = oldCoveredRows(gt, d)
                assertEquals(want, computeCoveredRows(gt, d), "n=$n ties=$ties rule=$it")
                val first = coveredRows(gt, d)
                assertEquals(want, first)
                assertSame(first, coveredRows(gt, d))                                  // computed once, then shared
                assertEquals(oldCoveredRows(gt, other), coveredRows(gt, other))      // another dataset: its own rows
                rules++
            }
        }
        println("covered rows identical for $rules rules")
    }
}

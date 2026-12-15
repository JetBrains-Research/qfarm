package org.jetbrains.bio.qfarm.evolution.coverage

import io.jenetics.Genotype
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import java.util.BitSet
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Covered rows listed by the kd tree (issue #82) equal the row scan of coveredRows (the former code, kept below
 * verbatim): random rules, bounds on data values or within / beyond the 1e-6 widening, two conditions on one
 * attribute, tied and continuous values, several leaf sizes. A rule with an attribute outside the tree, or another
 * dataset, falls back to the scan.
 */
class KdRowListTest {

    private val nAttr = 5                                   // attributes 0..3, 4 = RHS
    private val cfg = RuleInitConfig(rightAttrIndex = nAttr - 1, bounds = Array(nAttr) { doubleArrayOf(0.0, 1.0) }, percentile = { _, p -> p })

    @AfterTest
    fun restore() = CoveredRowsCache.reset()

    /** The row scan of coveredRows before #82, verbatim. */
    private fun oldCoveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet {
        val lhs = genotype[0] as RuleSideChromosome
        var k = 0
        for (i in 0 until lhs.length()) if (!lhs[i].isDefault) k++
        val idx = IntArray(k); val lo = DoubleArray(k); val hi = DoubleArray(k)
        k = 0
        val eps = 1e-6
        for (i in 0 until lhs.length()) {
            val g = lhs[i]
            if (!g.isDefault) { idx[k] = g.attributeIndex; lo[k] = g.lowerBound - eps; hi[k] = g.upperBound + eps; k++ }
        }
        val out = BitSet(data.size)
        for (r in data.indices) {
            val row = data[r]
            var inside = true
            for (j in idx.indices) {
                val v = row[idx[j]]
                if (v < lo[j] || v > hi[j]) { inside = false; break }
            }
            if (inside) out.set(r)
        }
        return out
    }

    private fun data(n: Int, r: Random, ties: Boolean) =
        List(n) { DoubleArray(nAttr) { j -> if (j == nAttr - 1) 0.0 else if (ties) r.nextInt(11) * 0.1 else r.nextDouble() } }

    private fun gene(r: Random, a: Int, values: List<DoubleArray>): AttributeGene {
        val x = r.nextDouble(); val y = r.nextDouble()
        val v = values[r.nextInt(values.size)][a]
        val (lo, hi) = when (r.nextInt(7)) {
            0 -> 0.0 to 1.0; 1 -> min(x, y) to max(x, y); 2 -> v to min(1.0, v + 0.3); 3 -> v to v
            4 -> min(1.0, v + 5e-7) to 1.0; 5 -> min(1.0, v + 2e-6) to 1.0; else -> 0.0 to max(0.0, v - 5e-7)
        }
        return AttributeGene(a, lo, hi, 0.0, 1.0, lo, hi, cfg)
    }

    private fun genotype(r: Random, values: List<DoubleArray>, attrs: List<Int>): Genotype<AttributeGene> {
        val chosen = attrs.shuffled(r).take(1 + r.nextInt(attrs.size)).toMutableList()
        if (r.nextInt(5) == 0) chosen += chosen[0]                                   // two conditions on one attribute
        return Genotype.of(RuleSideChromosome(ISeq.of(chosen.map { gene(r, it, values) }), cfg))
    }

    @Test
    fun kdListsEqualTheRowScan() {
        var rules = 0
        for (n in listOf(1, 40, 1000, 10_000)) for (ties in listOf(false, true)) for (leaf in listOf(1, 8, 32)) {
            val r = Random(n * 17 + leaf + if (ties) 3 else 0)
            val d = data(n, r, ties)
            val ds = DatasetWithHeader(List(nAttr) { "a$it" }, d, IntArray(n) { if (r.nextDouble() < 0.3) 1 else 0 })
            val sorted = computeSortedColumns(ds.data)
            val treeAttrs = listOf(0, 1, 2)
            val o = CountingKdTreeOracle.fromDataset(ds, treeAttrs, computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = leaf)
            repeat(if (n >= 10_000) 300 else 800) {
                val gt = genotype(r, d, treeAttrs)
                val out = BitSet(n)
                assertTrue(o.listRows(gt, 1e-6, out))
                assertEquals(oldCoveredRows(gt, d), out, "n=$n ties=$ties leaf=$leaf rule=$it")
                rules++
            }
            // attribute 3 is not in the tree: no list, the scan is used
            val gtOut = Genotype.of(RuleSideChromosome(ISeq.of(gene(r, 0, d), AttributeGene(3, 0.2, 0.5, 0.0, 1.0, 0.2, 0.5, cfg)), cfg))
            assertFalse(o.listRows(gtOut, 1e-6, BitSet(n)))
            o.close()
        }
        println("kd row lists identical to the row scan for $rules rules")
    }

    @Test
    fun coveredRowsUsesARegisteredTreeAndFallsBackOtherwise() {
        val r = Random(82)
        val n = 3000
        val d = data(n, r, ties = false)
        val other = data(n, Random(83), ties = false)
        val ds = DatasetWithHeader(List(nAttr) { "a$it" }, d, IntArray(n))
        val sorted = computeSortedColumns(ds.data)
        val o = CountingKdTreeOracle.fromDataset(ds, listOf(0, 1, 2), computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted))
        RowListers.register(o)
        try {
            repeat(500) {
                val gt = genotype(r, d, listOf(0, 1, 2, 3))                       // some rules use attribute 3 (scan)
                assertEquals(oldCoveredRows(gt, d), computeCoveredRows(gt, ds.data))
                assertEquals(oldCoveredRows(gt, other), computeCoveredRows(gt, other))   // other rows: scan
            }
        } finally {
            RowListers.unregister(o)
        }
    }
}

package org.jetbrains.bio.qfarm.evaluation.fronts

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evolution.IndexPool
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** The cached, column-wise, parallel [toPFSeries] gives exactly what the former row-by-row scan gave. */
class FrontMetricsTest {

    private val nAttr = 6
    private val bounds = Array(nAttr) { doubleArrayOf(0.0, 1.0) }
    private val cfg = RuleInitConfig(rightAttrIndex = nAttr - 1, bounds = bounds, percentile = { _, p -> p })
    private val pool = IndexPool(emptySet())

    private fun dataset(seed: Int, n: Int = 3000): DatasetWithHeader {
        val r = Random(seed)
        // values on a 0.05 grid (many rows exactly on a bound), ~4 % NaN in attributes 1 and 3
        val data = List(n) {
            DoubleArray(nAttr) { j ->
                if ((j == 1 || j == 3) && r.nextDouble() < 0.04) Double.NaN else (r.nextInt(21) * 0.05)
            }
        }
        val labels = IntArray(n) { i -> if (r.nextDouble() < 0.1 + 0.6 * (data[i][0].takeIf { !it.isNaN() } ?: 0.0) * 0.5) 1 else 0 }
        return DatasetWithHeader(List(nAttr) { "a$it" }, data, labels)
    }

    private fun gene(idx: Int, lo: Double, hi: Double) = AttributeGene(idx, lo, hi, 0.0, 1.0, lo, hi, cfg)

    private fun front(seed: Int, size: Int): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> {
        val r = Random(seed)
        return ISeq.of((0 until size).map {
            val attrs = (0 until nAttr - 1).shuffled(r).take(1 + r.nextInt(3))
            val genes = attrs.map { a ->
                when (r.nextInt(5)) {
                    0 -> gene(a, 0.0, 1.0)                                  // default gene (ignored)
                    else -> {
                        val x = r.nextInt(21) * 0.05; val y = r.nextInt(21) * 0.05
                        gene(a, min(x, y), max(x, y))
                    }
                }
            }
            val chrom = RuleSideChromosome(ISeq.of(genes), cfg, pool)
            Phenotype.of(Genotype.of(chrom), 0L, Vec.of(r.nextDouble() * 100, r.nextDouble()))
        })
    }

    /** The former implementation of toPFSeries, kept as the reference. */
    private fun reference(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, ds: DatasetWithHeader): Pair<List<ConfusionMetrics>, Int?> {
        val data = ds.data
        var bestScore = Double.POSITIVE_INFINITY
        var bestIdx = -1
        val out = mutableListOf<ConfusionMetrics>()
        for ((i, pt) in front.withIndex()) {
            val lhs = pt.genotype()[0] as RuleSideChromosome
            val active = lhs.filterNotNull().filter { !it.isDefault }
            var tp = 0; var fp = 0; var fn = 0; var tn = 0
            val labels = ds.labels
            for (rowIdx in data.indices) {
                val row = data[rowIdx]
                val yOk = labels[rowIdx] == 1
                if (active.any { row[it.attributeIndex].isNaN() }) continue
                val xOk = active.all { g -> val v = row[g.attributeIndex]; v >= g.lowerBound && v <= g.upperBound }
                if (xOk) { if (yOk) tp++ else fp++ } else { if (yOk) fn++ else tn++ }
            }
            val d1 = fp + tn; val d2 = fn + tp
            val type1 = if (d1 > 0) fp.toDouble() / d1 else 0.0
            val type2 = if (d2 > 0) fn.toDouble() / d2 else 0.0
            val ratio = if (type2 > 0.0) type1 / type2 else Double.POSITIVE_INFINITY
            val score = when {
                type1 == 0.0 && type2 == 0.0 -> 0.0
                type1 == 0.0 || type2 == 0.0 -> Double.POSITIVE_INFINITY
                else -> abs((max(type1, type2) / min(type1, type2)) - 1.0)
            }
            out += ConfusionMetrics(tp, fp, tn, fn, type1, type2, ratio)
            if (score < bestScore) { bestScore = score; bestIdx = i }
        }
        return out to (if (bestIdx >= 0) bestIdx else null)
    }

    @Test
    fun `same counts, rates and best index as the row-by-row scan`() {
        FrontMetrics.reset()
        for (s in 0 until 6) {
            val ds = dataset(s)
            for (f in 0 until 4) {
                val fr = front(100 * s + f, size = 1 + 40 * f)
                val (refMetrics, refBest) = reference(fr, ds)
                val got = toPFSeries(fr, "x", ds)
                assertEquals(refMetrics, got.metrics, "metrics, dataset $s front $f")
                assertEquals(refBest, got.bestIndex, "bestIndex, dataset $s front $f")
                // second call (cached) and an equal front built anew give the same
                assertEquals(got, toPFSeries(fr, "x", ds))
                assertEquals(refMetrics, toPFSeries(ISeq.of(fr.toList()), "y", ds).metrics)
            }
        }
    }

    @Test
    fun `new labels or another dataset are not served from the cache`() {
        FrontMetrics.reset()
        val ds = dataset(7)
        val fr = front(3, 30)
        val before = toPFSeries(fr, "x", ds).metrics
        ds.labels = IntArray(ds.labels.size) { 1 - ds.labels[it] }             // new RHS
        val after = toPFSeries(fr, "x", ds).metrics
        assertNotEquals(before, after)
        assertEquals(reference(fr, ds).first, after)
        val other = dataset(8)
        assertEquals(reference(fr, other).first, toPFSeries(fr, "x", other).metrics)
    }

    @Test
    fun `many threads asking for the same front at once get the same result`() {
        FrontMetrics.reset()
        val ds = dataset(11)
        val fr = front(12, 80)
        val ref = reference(fr, ds)
        val results = (0 until 64).toList().parallelStream().map { toPFSeries(fr, "p", ds) }.toList()
        for (r in results) {
            assertEquals(ref.first, r.metrics)
            assertEquals(ref.second, r.bestIndex)
        }
    }

    @Test
    fun `empty front`() {
        val ds = dataset(1, n = 10)
        val got = toPFSeries(ISeq.empty(), "x", ds)
        assertEquals(emptyList(), got.metrics)
        assertEquals(null, got.bestIndex)
    }
}

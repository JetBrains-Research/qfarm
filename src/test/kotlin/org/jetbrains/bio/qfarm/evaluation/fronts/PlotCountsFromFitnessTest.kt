package org.jetbrains.bio.qfarm.evaluation.fronts

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evaluation.evaluateRule
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Plot counts decoded from the fitness (issue #29) equal the former row-by-row scan (kept below verbatim): for rules
 * whose fitness was counted by the kd tree, for rules without fitness and for rules covering no row (both scanned).
 */
class PlotCountsFromFitnessTest {

    private val nAttr = 4                                  // attributes 0..2 searched, 3 = RHS
    private val cfg = RuleInitConfig(rightAttrIndex = nAttr - 1, bounds = Array(nAttr) { doubleArrayOf(0.0, 1.0) }, percentile = { _, p -> p })

    @AfterTest
    fun restore() = FrontMetrics.reset()

    private fun dataset(n: Int, seed: Int, ties: Boolean, posRate: Double): DatasetWithHeader {
        val r = Random(seed)
        val data = List(n) { DoubleArray(nAttr) { j -> if (j == 3) 0.0 else if (ties) r.nextInt(11) * 0.1 else r.nextDouble() } }
        return DatasetWithHeader(List(nAttr) { "a$it" }, data, IntArray(n) { if (r.nextDouble() < posRate) 1 else 0 })
    }

    private fun genotype(r: Random): Genotype<AttributeGene> {
        val attrs = (0 until 3).shuffled(r).take(1 + r.nextInt(3))
        val genes = attrs.map { a ->
            val x = r.nextDouble(); val y = r.nextDouble()
            // wide, narrow and very narrow intervals (often no row), bounds on data values when the data has ties
            val (lo, hi) = when (r.nextInt(5)) {
                0 -> 0.0 to 1.0; 1 -> min(x, y) to max(x, y); 2 -> min(x, y) * 0.2 to 1.0
                3 -> x to x + 1e-4; else -> (r.nextInt(11) * 0.1) to min(1.0, r.nextInt(11) * 0.1 + 0.3)
            }
            AttributeGene(a, lo, hi, 0.0, 1.0, lo, hi, cfg)
        }
        return Genotype.of(RuleSideChromosome(ISeq.of(genes), cfg))
    }

    /** The former FrontMetrics.compute scan, verbatim. */
    private fun scan(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, ds: DatasetWithHeader): List<IntArray> {
        val n = ds.data.size
        val labels = ds.labels
        return (0 until front.size()).map { i ->
            val lhs = front[i].genotype()[0] as RuleSideChromosome
            val active = lhs.filterNotNull().filter { !it.isDefault }
            val c = Array(active.size) { k -> DoubleArray(n) { ds.data[it][active[k].attributeIndex] } }
            val lo = DoubleArray(active.size) { active[it].lowerBound }
            val hi = DoubleArray(active.size) { active[it].upperBound }
            var tp = 0; var fp = 0; var tn = 0; var fn = 0
            for (r in 0 until n) {
                var missing = false
                var inside = true
                for (k in c.indices) {
                    val v = c[k][r]
                    if (v.isNaN()) { missing = true; break }
                    if (!(v >= lo[k] && v <= hi[k])) inside = false
                }
                if (missing) continue
                val yOk = labels[r] == 1
                if (inside) { if (yOk) tp++ else fp++ } else { if (yOk) fn++ else tn++ }
            }
            intArrayOf(tp, fp, tn, fn)
        }
    }

    @Test
    fun countsFromFitnessEqualTheScan() {
        var rules = 0; var decoded = 0
        for (n in listOf(50, 1000, 10_000)) for (ties in listOf(false, true)) for (posRate in listOf(0.02, 0.2, 0.6)) {
            val ds = dataset(n, n * 7 + (if (ties) 1 else 0) + (posRate * 100).toInt(), ties, posRate)
            val sorted = computeSortedColumns(ds.data)
            val oracle = CountingKdTreeOracle.fromDataset(ds, listOf(0, 1, 2), computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = 32)
            val r = Random(n + (posRate * 1000).toInt())
            repeat(5) { f ->
                val phenos = List(300) {
                    val gt = genotype(r)
                    // every 10th rule without fitness (scanned); the rest with the kd-tree fitness, as in search
                    if (it % 10 == 9) Phenotype.of(gt, f.toLong()) else Phenotype.of(gt, f.toLong(), Vec.of(*evaluateRule(gt, oracle)))
                }
                val front = ISeq.of(phenos)
                FrontMetrics.reset(fromFitness = true)
                val got = FrontMetrics.of(front, ds).metrics
                val want = scan(front, ds)
                for (i in phenos.indices) {
                    val g = got[i]
                    assertEquals(want[i].toList(), listOf(g.tp, g.fp, g.tn, g.fn), "n=$n ties=$ties posRate=$posRate front=$f rule=$i")
                    if (phenos[i].isEvaluated && want[i][0] + want[i][1] > 0) decoded++
                    rules++
                }
                // the scan mode (validate) gives the same counts too
                FrontMetrics.reset(fromFitness = false)
                val scanned = FrontMetrics.of(front, ds).metrics
                for (i in phenos.indices) assertEquals(want[i].toList(), scanned[i].let { listOf(it.tp, it.fp, it.tn, it.fn) })
            }
            oracle.close()
        }
        println("plot counts identical for $rules rules ($decoded decoded from the fitness, the rest scanned)")
    }
}

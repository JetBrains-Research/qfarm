package org.jetbrains.bio.qfarm.core

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.engine.Constraint
import io.jenetics.ext.moea.Vec
import io.jenetics.util.Factory
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The early support decision (issue #29) gives the same answers as the exact count: on random rule boxes against
 * the exact kd-tree count, and for the whole constraint against the former SupportThresholdConstraint (kept below
 * verbatim): same test() result for every rule, same replacement chosen by repair(). Realistic limits only:
 * minSupport <= rows / 2 <= maxSupport.
 */
class SupportWithinTest {

    private val nAttr = 4                                  // attributes 0..2 searched, 3 = RHS
    private val cfg = RuleInitConfig(rightAttrIndex = nAttr - 1, bounds = Array(nAttr) { doubleArrayOf(0.0, 1.0) }, percentile = { _, p -> p })

    private fun dataset(n: Int, seed: Int, ties: Boolean): DatasetWithHeader {
        val r = Random(seed)
        val data = List(n) { DoubleArray(nAttr) { j -> if (j == 3) 0.0 else if (ties) r.nextInt(11) * 0.1 else r.nextDouble() } }
        return DatasetWithHeader(List(nAttr) { "a$it" }, data, IntArray(n) { if (r.nextDouble() < 0.2) 1 else 0 })
    }

    private fun oracle(ds: DatasetWithHeader): CountingKdTreeOracle {
        val sorted = computeSortedColumns(ds.data)
        return CountingKdTreeOracle.fromDataset(ds, listOf(0, 1, 2), computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = 32)
    }

    /** min <= n/2 <= max, including max exactly n, just below n and far above n. */
    private fun limits(n: Int) = listOf(
        1 to 1_000_000, 1 to n, 1 to n - 1, 1 to (0.9 * n).toInt(), 1 to n / 2,
        n / 20 to n, n / 10 to (0.95 * n).toInt(), n / 4 to (0.75 * n).toInt(), n / 2 to n / 2, n / 2 to n
    )

    private fun genotype(r: Random): Genotype<AttributeGene> {
        val attrs = (0 until 3).shuffled(r).take(1 + r.nextInt(3))
        val genes = attrs.map { a ->
            val x = r.nextDouble(); val y = r.nextDouble()
            // wide and narrow intervals, sometimes the full range (default gene)
            val (lo, hi) = when (r.nextInt(4)) { 0 -> 0.0 to 1.0; 1 -> min(x, y) to max(x, y); 2 -> min(x, y) * 0.2 to 1.0; else -> 0.0 to 0.8 + 0.2 * x }
            AttributeGene(a, lo, hi, 0.0, 1.0, lo, hi, cfg)
        }
        return Genotype.of(RuleSideChromosome(ISeq.of(genes), cfg))
    }

    @Test
    fun boxDecisionEqualsExactCount() {
        var cases = 0
        for (n in listOf(50, 1000, 10_000)) for (ties in listOf(false, true)) {
            val o = oracle(dataset(n, n + if (ties) 1 else 0, ties))
            val r = Random(n)
            repeat(3000) {
                val qMin = DoubleArray(3); val qMax = DoubleArray(3)
                for (d in 0 until 3) {
                    val x = r.nextDouble(); val y = r.nextDouble()
                    when (r.nextInt(3)) { 0 -> { qMin[d] = -1.0; qMax[d] = 2.0 }; 1 -> { qMin[d] = min(x, y); qMax[d] = max(x, y) }; else -> { qMin[d] = x * 0.3; qMax[d] = 2.0 } }
                }
                val exact = o.supportRange(qMin, qMax)
                for ((lo, hi) in limits(n)) {
                    assertEquals(exact in lo..hi, o.supportWithinBox(qMin, qMax, lo, hi), "n=$n ties=$ties support=$exact limits=$lo..$hi")
                    cases++
                }
            }
            o.close()
        }
        println("box decisions: $cases identical to the exact count")
    }

    @Test
    fun constraintSameAsBefore() {
        var tests = 0; var repairs = 0
        for (n in listOf(1000, 10_000)) for (ties in listOf(false, true)) {
            val o = oracle(dataset(n, 7 * n + if (ties) 1 else 0, ties))
            for ((lo, hi) in limits(n)) {
                val r = Random(lo * 31 + hi)
                // both constraints draw replacements from the same fixed sequence of rules
                val pool = List(4000) { genotype(r) }
                class Seq : Factory<Genotype<AttributeGene>> { var i = 0; override fun newInstance() = pool[i++ % pool.size] }
                val fOld = Seq(); val fNew = Seq()
                val old: Constraint<AttributeGene, Vec<DoubleArray>> = OldSupportThresholdConstraint(fOld, o, lo, hi)
                val new: Constraint<AttributeGene, Vec<DoubleArray>> = SupportThresholdConstraint(fNew, o, lo, hi)
                repeat(600) { k ->
                    val p = Phenotype.of<AttributeGene, Vec<DoubleArray>>(genotype(r), 1L)
                    val t = old.test(p)
                    assertEquals(t, new.test(p), "test() n=$n limits=$lo..$hi")
                    tests++
                    if (!t || k % 10 == 0) {
                        val a = old.repair(p, 2L); val b = new.repair(p, 2L)
                        assertSame(a.genotype(), b.genotype(), "repair() n=$n limits=$lo..$hi")
                        repairs++
                    }
                }
                assertEquals(fOld.i, fNew.i, "same number of replacement draws")
            }
            o.close()
        }
        println("constraint: $tests test() and $repairs repair() results identical to the former code")
    }
}

// ---------------- former implementation (HEAD before this change), verbatim ----------------

private class OldSupportThresholdConstraint(
    private val genotypeFactory: Factory<Genotype<AttributeGene>>,
    private val oracle: CountingKdTreeOracle,
    private val minSupport: Int,
    private val maxSupport: Int,
    private val maxAttempts: Int = 10,
    /**
     * Count the support with the oracle even for evaluated individuals. Needed when the fitness is
     * weighted (online epochs): its first objective is then the weighted support, not the row count.
     */
    private val rawSupportOnly: Boolean = false
) : Constraint<AttributeGene, Vec<DoubleArray>> {

    override fun test(individual: Phenotype<AttributeGene, Vec<DoubleArray>>): Boolean {
        val sx = if (individual.isEvaluated && !rawSupportOnly) {
            individual.fitness().data()[0].toInt()
        } else {
            oracle.supportOf(individual.genotype())
        }

        return sx in minSupport..maxSupport
    }

    override fun repair(
        individual: Phenotype<AttributeGene, Vec<DoubleArray>>,
        generation: Long
    ): Phenotype<AttributeGene, Vec<DoubleArray>> {

        val sx0 = if (individual.isEvaluated && !rawSupportOnly) {
            individual.fitness().data()[0].toInt()
        } else {
            oracle.supportOf(individual.genotype())
        }

        var bestGenotype: Genotype<AttributeGene>? = null
        var bestGap = Int.MAX_VALUE
        var attempts = 0

        while (attempts < maxAttempts) {
            val candidate = genotypeFactory.newInstance()
            val sx = oracle.supportOf(candidate)

            if (sx in minSupport..maxSupport) {
                return Phenotype.of(candidate, generation)
            }

            val gap = oldGapToRange(sx, minSupport, maxSupport)

            if (gap < bestGap) {
                bestGap = gap
                bestGenotype = candidate
            }

            attempts++
        }

        return if (bestGenotype != null && oldGapToRange(sx0, minSupport, maxSupport) > bestGap) {
            Phenotype.of(bestGenotype, generation)
        } else {
            individual
        }
    }
}

/** Distance from x to [lo, hi]; zero if inside. */
private fun oldGapToRange(x: Int, lo: Int, hi: Int): Int =
    when {
        x < lo -> lo - x
        x > hi -> x - hi
        else -> 0
    }
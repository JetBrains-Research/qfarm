package org.jetbrains.bio.qfarm.output.tree

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.compare.RAMP
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.sortedColumns
import kotlin.math.max
import kotlin.math.roundToInt

/** Share of an attribute's rows covered by one rule condition, as a range on the 0..100 axis. */
data class Interval(
    val attr: String,
    val lo: Double,
    val hi: Double,
    /** Online epoch that found the rule of this condition (1 = the evolution as before). */
    val epoch: Int = 1
)

/** Number of values of the ascending [col] that are strictly below [v]. */
private fun countBelow(col: DoubleArray, v: Double): Int {
    var lo = 0
    var hi = col.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (col[mid] < v) lo = mid + 1 else hi = mid
    }
    return lo
}

/** Number of values of the ascending [col] that are at or below [v]. */
private fun countAtMost(col: DoubleArray, v: Double): Int {
    var lo = 0
    var hi = col.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (col[mid] <= v) lo = mid + 1 else hi = mid
    }
    return lo
}

/**
 * The part of the ascending column [col] that the real interval [lo, hi] really covers.
 *
 * Rules are optimized in quantile space and their real bounds come from interpolating the sorted
 * column, so a bound can land inside a run of equal values — a run the rule then covers in full.
 * The range therefore starts at the leftmost row holding [lo] and ends at the rightmost row
 * holding [hi]: on a discrete attribute whose most frequent value fills 0..40%, a condition
 * optimized as (5%, 10%) is summarized as the 0..40% it actually selects.
 */
fun coveredPercentRange(col: DoubleArray, lo: Double, hi: Double): Pair<Double, Double> {
    val n = col.size

    return 100.0 * countBelow(col, lo) / n to 100.0 * countAtMost(col, hi) / n
}

/**
 * One [Interval] per non-default condition of every rule of [front] that is inside the support
 * window — the same rules the Pareto front plot shows. [epochs] (aligned with [front], null = all
 * epoch 1) tags each interval with the epoch of its rule.
 */
fun ruleIntervals(
    front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    epochs: IntArray? = null
): List<Interval> =
    front.asList().withIndex().filter { (_, pt) ->
        val support = pt.fitness().data()[0]
        support >= hp.minSupport && support <= hp.maxSupport
    }.flatMap { (i, pt) ->
        val epoch = epochs?.getOrNull(i) ?: 1
        (pt.genotype()[0] as RuleSideChromosome)
            .asSequence()
            .filterNotNull()
            .filter { !it.isDefault }
            .map { gene ->
                val (lo, hi) = coveredPercentRange(
                    sortedColumns[gene.attributeIndex],
                    gene.lowerBound,
                    gene.upperBound
                )
                Interval(columnNames[gene.attributeIndex], lo, hi, epoch)
            }
            .toList()
    }

/** Map [0,1] → character */
private fun coverageChar(c: Double): Char {
    val idx = (c.coerceIn(0.0, 1.0) * (RAMP.length - 1)).roundToInt()
    return RAMP[idx]
}

/**
 * Build 20-bin boxed coverage bars per attribute.
 * Normalized to max (shape-based).
 */
fun buildCoverageBars(
    intervals: List<Interval>,
    bins: Int = 20
): Map<String, String> {

    val byAttr = intervals.groupBy { it.attr }
    val result = mutableMapOf<String, String>()

    for ((attr, ranges) in byAttr) {

        val coverages = DoubleArray(bins)

        for (r in ranges) {
            val lo = r.lo
            val hi = r.hi
            if (hi <= lo) continue

            val width = hi - lo
            val nSamples = max(20, width.roundToInt())

            for (k in 0 until nSamples) {
                val x = lo + (hi - lo) * k / (nSamples - 1)
                val bin = ((x / 100.0) * bins)
                    .toInt()
                    .coerceIn(0, bins - 1)
                coverages[bin] += 1.0
            }
        }

        val maxCov = coverages.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val bar = buildString {
            for (i in 0 until bins) {
                append(coverageChar(coverages[i] / maxCov))
            }
        }

        result[attr] = "|$bar|"
    }

    return result
}

/** Coverage bars of the rules of [front], computed from their genes (see [ruleIntervals]). */
fun buildBarsFromFront(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>): Map<String, String> =
    buildCoverageBars(ruleIntervals(front))

/**
 * Per attribute and bin of the bars of [buildCoverageBars]: the share of the bin's coverage that comes
 * from the rules of each epoch (index e - 1; all zero for an empty bin). Same sampling as the bars, so
 * the shares belong exactly to the drawn heights.
 */
fun coverageEpochShares(
    intervals: List<Interval>,
    bins: Int = 20
): Map<String, List<DoubleArray>> {
    val nEpochs = intervals.maxOfOrNull { it.epoch } ?: 1
    return intervals.groupBy { it.attr }.mapValues { (_, ranges) ->
        val cov = Array(bins) { DoubleArray(nEpochs) }
        for (r in ranges) {
            if (r.hi <= r.lo) continue
            val nSamples = max(20, (r.hi - r.lo).roundToInt())
            for (k in 0 until nSamples) {
                val x = r.lo + (r.hi - r.lo) * k / (nSamples - 1)
                val bin = ((x / 100.0) * bins).toInt().coerceIn(0, bins - 1)
                cov[bin][r.epoch - 1] += 1.0
            }
        }
        cov.map { b -> val t = b.sum(); if (t > 0) DoubleArray(nEpochs) { b[it] / t } else DoubleArray(nEpochs) }
    }
}

/** Epoch shares of the coverage bars of the rules of [front] (see [coverageEpochShares]). */
fun epochSharesFromFront(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, epochs: IntArray?): Map<String, List<DoubleArray>> =
    coverageEpochShares(ruleIntervals(front, epochs))

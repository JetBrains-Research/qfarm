package org.jetbrains.bio.qfarm.evolution.coverage

import io.jenetics.Genotype
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import java.util.BitSet
import java.util.random.RandomGenerator
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Wilson score lower bound of a proportion k / n (one-sided, quantile z). 0 for n = 0. */
fun wilsonLower(k: Double, n: Double, z: Double): Double {
    if (n <= 0.0) return 0.0
    val p = k / n
    val z2 = z * z
    val centre = p + z2 / (2 * n)
    val spread = z * sqrt(max(p * (1 - p) / n + z2 / (4 * n * n), 0.0))
    return (centre - spread) / (1 + z2 / n)
}

/** Rows covered by a rule: the inclusion test of computeFrontScores (bounds widened by 1e-6). */
fun coveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet {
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

/** A rule accepted by an epoch: its covered rows, raw counts and the epoch that found it. */
class AcceptedRule(val rows: BitSet, val support: Int, val positives: Int, val epoch: Int) {
    fun lowerBound(z: Double): Double = wilsonLower(positives.toDouble(), support.toDouble(), z)
}

/**
 * Explained-ness of every row (meaningful for positives): the best (LB - base) / (bestLB - base) over
 * the rules covering it, clipped to [0, 1]; bestLB = the largest lower bound among [rules]. Measured
 * against the strongest rule found, so that a weak signal (best rules at twice the base rate) can count
 * as explained. All 0 when no rule's lower bound beats the base rate.
 */
fun explainedness(rules: List<AcceptedRule>, rows: Int, base: Double, z: Double): DoubleArray {
    val e = DoubleArray(rows)
    if (rules.isEmpty()) return e
    val lb = DoubleArray(rules.size) { rules[it].lowerBound(z) }
    val top = lb.max()
    if (top <= base) return e
    for ((i, rule) in rules.withIndex()) {
        val g = ((lb[i] - base) / (top - base)).coerceIn(0.0, 1.0)
        if (g <= 0.0) continue
        var r = rule.rows.nextSetBit(0)
        while (r >= 0) {
            if (g > e[r]) e[r] = g
            r = rule.rows.nextSetBit(r + 1)
        }
    }
    return e
}

/** Row scores: the best Wilson lower bound of the rules covering the row (0 if none covers it). */
fun bestLowerBoundScores(rules: List<AcceptedRule>, rows: Int, z: Double): DoubleArray {
    val s = DoubleArray(rows)
    for (rule in rules) {
        val lb = rule.lowerBound(z)
        var r = rule.rows.nextSetBit(0)
        while (r >= 0) {
            if (lb > s[r]) s[r] = lb
            r = rule.rows.nextSetBit(r + 1)
        }
    }
    return s
}

/**
 * Equal-count percentile bins of the node's attributes: the cell of every row. A value's percentile
 * is its mid-rank among the column's sorted values, so equal values share a bin.
 */
class PercentileGrid private constructor(
    /** Number of dimensions. */
    val d: Int,
    val k: Int,
    /** Bin of every row in every dimension: bin[r * d + j]. */
    val bin: IntArray,
    rows: Int
) {
    val cells: Int = k.toDouble().pow(d).toInt()
    val cellOfRow = IntArray(rows)

    /** Grid over the node attributes [attributes] of [data]. */
    constructor(data: List<DoubleArray>, attributes: List<Int>, sortedColumns: List<DoubleArray>, k: Int) :
        this(attributes.size, k, binsOf(attributes.map { a -> DoubleArray(data.size) { data[it][a] } }, attributes.map { sortedColumns[it] }, k), data.size)

    init {
        for (r in 0 until rows) {
            var c = 0
            for (j in 0 until d) c = c * k + bin[r * d + j]
            cellOfRow[r] = c
        }
    }

    fun coordinates(cell: Int): IntArray {
        val out = IntArray(d)
        var c = cell
        for (j in d - 1 downTo 0) { out[j] = c % k; c /= k }
        return out
    }

    fun cell(coords: IntArray): Int {
        var c = 0
        for (j in 0 until d) c = c * k + coords[j]
        return c
    }

    companion object {
        fun bins(rows: Int, d: Int, rowsPerCell: Int, minBins: Int, maxBins: Int): Int =
            floor((rows.toDouble() / rowsPerCell).pow(1.0 / d)).toInt().coerceIn(minBins, maxBins)

        /** Grid over arbitrary per-row columns (e.g. an attribute and a prediction), equal-count bins by mid-rank. */
        fun fromColumns(columns: List<DoubleArray>, k: Int): PercentileGrid {
            val rows = columns.first().size
            return PercentileGrid(columns.size, k, binsOf(columns, columns.map { it.sortedArray() }, k), rows)
        }

        /** Mid-rank percentile of [v] in the ascending [col] (equal values share it). */
        fun percentileOf(col: DoubleArray, v: Double): Double {
            val n = col.size
            val loIdx = lowerIndex(col, v)
            val hiIdx = upperIndex(col, v) - 1
            return if (n <= 1) 0.0 else (loIdx + hiIdx) / 2.0 / (n - 1)
        }

        private fun binsOf(columns: List<DoubleArray>, sorted: List<DoubleArray>, k: Int): IntArray {
            val d = columns.size
            val rows = columns.first().size
            val out = IntArray(rows * d)
            for (j in 0 until d) for (r in 0 until rows) {
                out[r * d + j] = min(k - 1, floor(percentileOf(sorted[j], columns[j][r]) * k).toInt())
            }
            return out
        }

        private fun lowerIndex(a: DoubleArray, v: Double): Int {
            var lo = 0; var hi = a.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (a[m] < v) lo = m + 1 else hi = m }
            return lo
        }

        private fun upperIndex(a: DoubleArray, v: Double): Int {
            var lo = 0; var hi = a.size
            while (lo < hi) { val m = (lo + hi) ushr 1; if (a[m] <= v) lo = m + 1 else hi = m }
            return lo
        }
    }
}

/** Decision of one coverage test. [box] is in percentiles, one (low, high) pair per node attribute. */
data class CoverageResult(
    val go: Boolean,
    val pValue: Double,
    val observed: Double,
    val nullMax: Double,
    val unexplainedPositives: Int,
    val regions: Int,
    val box: List<Pair<Double, Double>>?,
    val skipped: String? = null,
    /** Cells of the largest flagged region (to rebuild the seed box from its rows). */
    val regionCells: IntArray? = null,
    /** The space the test ran in: "grid", "coarse grid" or "projected" (new attribute x parent prediction). */
    val space: String = "grid",
    /** Bins per dimension of that space. */
    val bins: Int = 0
)

private class Regions(val count: Int, val largestPositives: Double, val largestCells: IntArray)

/** Elevated cells and their connected regions; [flagged] are the positives of interest among [active] rows. */
private fun regions(grid: PercentileGrid, active: BooleanArray, flagged: IntArray, z: Double): Regions {
    val nCells = grid.cells
    val n = DoubleArray(nCells); val kpos = DoubleArray(nCells)
    var totalActive = 0.0; var totalFlagged = 0.0
    for (r in active.indices) if (active[r]) {
        val c = grid.cellOfRow[r]
        n[c] += 1.0; totalActive += 1.0
        if (flagged[r] == 1) { kpos[c] += 1.0; totalFlagged += 1.0 }
    }
    if (totalFlagged == 0.0) return Regions(0, 0.0, IntArray(0))
    val ref = totalFlagged / totalActive
    val d = grid.d; val k = grid.k
    val offsets = neighbourOffsets(d, includeSelf = true)
    val elevated = BooleanArray(nCells)
    val coords = IntArray(d)
    for (c in 0 until nCells) {
        val base = grid.coordinates(c)
        var ns = 0.0; var ks = 0.0
        for (off in offsets) {
            var ok = true
            for (j in 0 until d) { coords[j] = base[j] + off[j]; if (coords[j] !in 0 until k) { ok = false; break } }
            if (!ok) continue
            val cc = grid.cell(coords)
            ns += n[cc]; ks += kpos[cc]
        }
        elevated[c] = ns > 0 && wilsonLower(ks, ns, z) > ref
    }
    val neighbours = neighbourOffsets(d, includeSelf = false)
    val label = IntArray(nCells)
    var count = 0
    var bestPos = 0.0
    var bestCells = IntArray(0)
    val queue = IntArray(nCells)
    for (start in 0 until nCells) {
        if (!elevated[start] || label[start] != 0) continue
        count++
        var head = 0; var tail = 0
        queue[tail++] = start; label[start] = count
        var pos = 0.0
        val members = ArrayList<Int>()
        while (head < tail) {
            val c = queue[head++]
            members += c
            pos += kpos[c]
            val cc0 = grid.coordinates(c)
            for (off in neighbours) {
                var ok = true
                for (j in 0 until d) { coords[j] = cc0[j] + off[j]; if (coords[j] !in 0 until k) { ok = false; break } }
                if (!ok) continue
                val nb = grid.cell(coords)
                if (elevated[nb] && label[nb] == 0) { label[nb] = count; queue[tail++] = nb }
            }
        }
        if (pos > bestPos) { bestPos = pos; bestCells = members.toIntArray() }
    }
    return Regions(count, bestPos, bestCells)
}

private fun neighbourOffsets(d: Int, includeSelf: Boolean): List<IntArray> {
    val out = ArrayList<IntArray>()
    val total = 3.0.pow(d).toInt()
    for (i in 0 until total) {
        val off = IntArray(d); var x = i
        for (j in 0 until d) { off[j] = x % 3 - 1; x /= 3 }
        if (!includeSelf && off.all { it == 0 }) continue
        out += off
    }
    return out
}

/**
 * Coverage test: does the part of the data that the accepted rules do not explain still contain an
 * elevated region? Rows with explained-ness of at least [threshold] (covered by a rule that is strong
 * relative to the best one, positives and negatives alike) leave the data; on the remaining rows the
 * statistic is the number of positives in the largest elevated region (reference: the positive rate
 * of the remaining rows); "go" when it is larger than in each of [shuffles] shuffles of the labels
 * among the remaining rows (a 1 / (shuffles + 1) test).
 *
 * Removing only the explained positives would keep the negatives of the explained area, lower the
 * reference rate, and make any leftover area with background positives look elevated.
 */
fun coverageTest(
    grid: PercentileGrid,
    labels: IntArray,
    explained: DoubleArray,
    threshold: Double,
    z: Double,
    shuffles: Int,
    random: RandomGenerator
): CoverageResult {
    val rows = labels.size
    val active = BooleanArray(rows)
    val flagged = IntArray(rows)
    var unexplained = 0
    for (r in 0 until rows) {
        active[r] = explained[r] < threshold
        if (active[r] && labels[r] == 1) { flagged[r] = 1; unexplained++ }
    }
    if (unexplained < 5) {
        return CoverageResult(false, 1.0, 0.0, 0.0, unexplained, 0, null, skipped = "fewer than 5 unexplained positives")
    }
    val obs = regions(grid, active, flagged, z)
    val activeIdx = (0 until rows).filter { active[it] }.toIntArray()
    val values = IntArray(activeIdx.size) { flagged[activeIdx[it]] }
    val shuffled = IntArray(rows)
    var nullMax = 0.0
    var atLeast = 0
    repeat(shuffles) {
        for (i in values.size - 1 downTo 1) {
            val j = random.nextInt(i + 1)
            val t = values[i]; values[i] = values[j]; values[j] = t
        }
        java.util.Arrays.fill(shuffled, 0)
        for (i in activeIdx.indices) shuffled[activeIdx[i]] = values[i]
        val s = regions(grid, active, shuffled, z).largestPositives
        if (s > nullMax) nullMax = s
        if (s >= obs.largestPositives) atLeast++
    }
    val go = obs.count > 0 && obs.largestPositives > nullMax
    val box = if (!go) null else {
        val lo = IntArray(grid.d) { grid.k }; val hi = IntArray(grid.d) { -1 }
        for (c in obs.largestCells) {
            val co = grid.coordinates(c)
            for (j in 0 until grid.d) { lo[j] = min(lo[j], co[j]); hi[j] = max(hi[j], co[j]) }
        }
        (0 until grid.d).map { j -> lo[j].toDouble() / grid.k to (hi[j] + 1).toDouble() / grid.k }
    }
    return CoverageResult(go, (1.0 + atLeast) / (1.0 + shuffles), obs.largestPositives, nullMax, unexplained, obs.count, box,
        regionCells = obs.largestCells)
}

/**
 * Prediction of the rule set for every row: the confidence of the most specific accepted rule covering
 * it (the one with the smallest support; nested front rules make it the most local estimate), or the
 * base rate when no rule covers it.
 */
fun frontPredictions(rules: List<AcceptedRule>, rows: Int, base: Double): DoubleArray {
    val pred = DoubleArray(rows) { base }
    val bestSupport = IntArray(rows) { Int.MAX_VALUE }
    for (rule in rules) {
        if (rule.support == 0) continue
        val conf = rule.positives.toDouble() / rule.support
        var r = rule.rows.nextSetBit(0)
        while (r >= 0) {
            if (rule.support < bestSupport[r]) { bestSupport[r] = rule.support; pred[r] = conf }
            r = rule.rows.nextSetBit(r + 1)
        }
    }
    return pred
}

/**
 * Front-fit coverage test: does the data contain a region with clearly more positives than the rule set
 * predicts there? Each cell compares observed positives K with expected E = sum of [predicted] over its
 * rows (both smoothed over the 3^d neighbourhood); a cell is flagged when K - E > z * sqrt(sum p(1 - p))
 * and its observed rate beats the base rate (a rule there would have lift). Regions = connected flagged
 * cells; statistic = excess positives (K - E) in the largest region; "go" when it is larger than in each
 * of [draws] label sets drawn from the predictions themselves (the rule set explains the data).
 *
 * Unlike [coverageTest] it needs no explained-ness threshold, and a graded edge already predicted by a
 * wide rule is not flagged.
 */
fun frontFitTest(
    grid: PercentileGrid,
    labels: IntArray,
    predicted: DoubleArray,
    base: Double,
    z: Double,
    draws: Int,
    random: RandomGenerator,
    /** Sum each cell with its neighbours (3^d window); off for coarse grids, where a window would span whole attributes. */
    smooth: Boolean = true
): CoverageResult {
    val rows = labels.size
    val nCells = grid.cells
    val n = DoubleArray(nCells); val e = DoubleArray(nCells); val v = DoubleArray(nCells)
    for (r in 0 until rows) {
        val c = grid.cellOfRow[r]
        val p = predicted[r]
        n[c] += 1.0; e[c] += p; v[c] += p * (1 - p)
    }
    val d = grid.d; val k = grid.k
    val withSelf = neighbourOffsets(d, includeSelf = true)
    val neighbours = neighbourOffsets(d, includeSelf = false)
    val coords = IntArray(d)
    fun smooth(a: DoubleArray): DoubleArray {
        if (!smooth) return a
        val out = DoubleArray(nCells)
        for (c in 0 until nCells) {
            val base0 = grid.coordinates(c)
            var s = 0.0
            for (off in withSelf) {
                var ok = true
                for (j in 0 until d) { coords[j] = base0[j] + off[j]; if (coords[j] !in 0 until k) { ok = false; break } }
                if (ok) s += a[grid.cell(coords)]
            }
            out[c] = s
        }
        return out
    }
    val ns = smooth(n); val es = smooth(e); val vs = smooth(v)

    fun largestExcess(y: IntArray): Triple<Double, Int, IntArray> {
        val kpos = DoubleArray(nCells)
        for (r in 0 until rows) if (y[r] == 1) kpos[grid.cellOfRow[r]] += 1.0
        val ks = smooth(kpos)
        val flagged = BooleanArray(nCells) { c ->
            ns[c] > 0 && ks[c] - es[c] > z * kotlin.math.sqrt(max(vs[c], 1e-12)) && ks[c] / ns[c] > base
        }
        val label = IntArray(nCells); var count = 0
        var best = 0.0; var bestCells = IntArray(0)
        val queue = IntArray(nCells)
        for (start in 0 until nCells) {
            if (!flagged[start] || label[start] != 0) continue
            count++
            var head = 0; var tail = 0
            queue[tail++] = start; label[start] = count
            var excess = 0.0
            val members = ArrayList<Int>()
            while (head < tail) {
                val c = queue[head++]
                members += c
                excess += kpos[c] - e[c]
                val cc0 = grid.coordinates(c)
                for (off in neighbours) {
                    var ok = true
                    for (j in 0 until d) { coords[j] = cc0[j] + off[j]; if (coords[j] !in 0 until k) { ok = false; break } }
                    if (!ok) continue
                    val nb = grid.cell(coords)
                    if (flagged[nb] && label[nb] == 0) { label[nb] = count; queue[tail++] = nb }
                }
            }
            if (excess > best) { best = excess; bestCells = members.toIntArray() }
        }
        return Triple(best, count, bestCells)
    }

    val obsStart = System.nanoTime()
    val (obs, regionsCount, cells) = largestExcess(labels)
    org.jetbrains.bio.qfarm.util.Timings.add("COVERAGE.observed", System.nanoTime() - obsStart)
    val nullStart = System.nanoTime()
    var nullMax = 0.0
    var atLeast = 0
    val y = IntArray(rows)
    repeat(draws) {
        for (r in 0 until rows) y[r] = if (random.nextDouble() < predicted[r]) 1 else 0
        val s = largestExcess(y).first
        if (s > nullMax) nullMax = s
        if (s >= obs) atLeast++
    }
    val go = regionsCount > 0 && obs > nullMax
    val box = if (!go) null else {
        val lo = IntArray(d) { k }; val hi = IntArray(d) { -1 }
        for (c in cells) {
            val co = grid.coordinates(c)
            for (j in 0 until d) { lo[j] = min(lo[j], co[j]); hi[j] = max(hi[j], co[j]) }
        }
        (0 until d).map { j -> lo[j].toDouble() / k to (hi[j] + 1).toDouble() / k }
    }
    val unexplained = (0 until rows).count { labels[it] == 1 && predicted[it] <= base }
    org.jetbrains.bio.qfarm.util.Timings.add("COVERAGE.null_draws", System.nanoTime() - nullStart)
    return CoverageResult(go, (1.0 + atLeast) / (1.0 + draws), obs, nullMax, unexplained, regionsCount, box, regionCells = cells)
}

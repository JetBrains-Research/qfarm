package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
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

/**
 * Rows covered by a rule: the inclusion test of computeFrontScores (bounds widened by 1e-6). Computed once per rule
 * and dataset ([CoveredRowsCache]): the online epochs, the dedupe and the final front (weight fit and scores) ask for
 * the same rules. The returned set is shared: read only.
 */
fun coveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet = CoveredRowsCache.get(genotype, data)

/**
 * kd trees of the evolutions running now, so [computeCoveredRows] can list a rule's rows from a tree instead of
 * scanning every row. A tree is used only if it was built from the same rows and holds all the rule's attributes;
 * the list is the same as the scan's (same widened closed test).
 */
object RowListers {
    private val active = java.util.concurrent.ConcurrentHashMap.newKeySet<CountingKdTreeOracle>()

    fun register(oracle: CountingKdTreeOracle) { active.add(oracle) }
    fun unregister(oracle: CountingKdTreeOracle) { active.remove(oracle) }

    fun list(genotype: Genotype<AttributeGene>, data: List<DoubleArray>, widen: Double): BitSet? {
        for (o in active) {
            if (o.source !== data) continue
            val out = BitSet(data.size)
            if (o.listRows(genotype, widen, out)) return out
        }
        return null
    }
}

/** The covered rows of one rule, without the cache: from a kd tree if one applies (see [RowListers]), else a row scan. */
internal fun computeCoveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet =
    RowListers.list(genotype, data, 1e-6) ?: scanCoveredRows(genotype, data)

/** The covered rows of one rule by testing every row. */
internal fun scanCoveredRows(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet {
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

/**
 * Covered rows per (dataset rows, rule), shared by every caller of [coveredRows]. Rules are keyed by their genotype
 * (chromosome identity, weakly: an entry goes with its rule); datasets by identity.
 */
object CoveredRowsCache {
    private val byData = java.util.IdentityHashMap<List<DoubleArray>, java.util.WeakHashMap<Genotype<AttributeGene>, BitSet>>()

    /** Drops every entry (start of a run). */
    @Synchronized
    fun reset() = byData.clear()

    @Synchronized
    private fun mapOf(data: List<DoubleArray>) = byData.getOrPut(data) { java.util.WeakHashMap() }

    fun get(genotype: Genotype<AttributeGene>, data: List<DoubleArray>): BitSet {
        val map = mapOf(data)
        synchronized(map) { map[genotype] }?.let { return it }
        val rows = computeCoveredRows(genotype, data)
        synchronized(map) { return map.putIfAbsent(genotype, rows) ?: rows }
    }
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

        /** Mid-rank percentile of [v] in the ascending [col] (equal values share it). */
        private fun percentileOf(col: DoubleArray, v: Double): Double {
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
    val box: List<Pair<Double, Double>>?,
    val skipped: String? = null
)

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
 * A graded edge already predicted by a wide rule is not flagged (unlike a test on the rows the rules do not
 * explain, which was tried and dropped).
 */
fun frontFitTest(
    grid: PercentileGrid,
    labels: IntArray,
    predicted: DoubleArray,
    base: Double,
    z: Double,
    draws: Int,
    random: RandomGenerator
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
    // each cell is summed with its neighbours (3^d window)
    fun smooth(a: DoubleArray): DoubleArray {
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

    val (obs, regionsCount, cells) = largestExcess(labels)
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
    return CoverageResult(go, (1.0 + atLeast) / (1.0 + draws), obs, nullMax, box)
}

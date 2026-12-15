package org.jetbrains.bio.qfarm.evaluation.fronts

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.datasetWithHeader

data class ConfusionMetrics(
    val tp: Int,
    val fp: Int,
    val tn: Int,
    val fn: Int,

    val type1: Double,
    val type2: Double,
    val ratio: Double
)

data class PFSeries(
    val name: String,
    val front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    val metrics: List<ConfusionMetrics>? = null,
    /** Online epoch of each rule of [front] (null = not marked; set only in EPOCHS runs). */
    val epochs: IntArray? = null
)

/**
 * Confusion counts of every rule of a front on a dataset, as [toPFSeries] reports them. Computed once per (front, dataset)
 * and cached: the same fronts are counted by the front plots (the parent once per child), the representative-rules
 * table and tree.jsonl. The counts are exact and identical to a row-by-row scan: a row with NaN in any of the rule's
 * attributes is left out, a row is covered when every attribute value lies in [lo, hi].
 *
 * In `search` ([reset] with fromFitness = true) the counts come from each rule's fitness instead of a scan: the
 * fitness is (support, confidence) counted by the kd tree on the same rows and labels with the same closed test, so
 * tp = confidence x support, fp = support - tp, fn = P - tp, tn = N - fp. A rule whose fitness does not decode to
 * whole counts (not evaluated, support 0, out of range) is scanned as before. `validate` counts on a different
 * dataset than the fitness, so it always scans.
 */
object FrontMetrics {
    class Result(val metrics: List<ConfusionMetrics>)

    private class Columns(val data: List<DoubleArray>) {
        private val cols = arrayOfNulls<DoubleArray>(data.firstOrNull()?.size ?: 0)
        fun col(j: Int): DoubleArray = cols[j] ?: synchronized(this) {
            cols[j] ?: DoubleArray(data.size) { data[it][j] }.also { cols[j] = it }
        }
    }

    private class Cache(val labels: IntArray) {
        // a Lazy per front: callers asking for the same front at the same time (the parent of children plotted in
        // parallel) wait for one computation; once computed the Lazy drops its initializer (and so the front)
        val fronts = java.util.WeakHashMap<ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, Lazy<Result>>()
    }

    // Keyed by dataset identity (rows are never changed in place). Counts are also tied to the labels array: a new
    // labels array (new RHS) starts a fresh cache. Fronts are looked up by content (ISeq equality); the weak keys let
    // entries go with their front, and a Result never references the front.
    private val columns = java.util.IdentityHashMap<DatasetWithHeader, Columns>()
    private val caches = java.util.IdentityHashMap<DatasetWithHeader, Cache>()

    @Synchronized
    private fun columnsOf(ds: DatasetWithHeader): Columns = columns.getOrPut(ds) { Columns(ds.data) }

    @Synchronized
    private fun cacheOf(ds: DatasetWithHeader): Cache {
        val labels = ds.labels
        val c = caches[ds]
        if (c != null && c.labels === labels) return c
        return Cache(labels).also { caches[ds] = it }
    }

    @Volatile
    private var fromFitness = false

    /**
     * Drops the cached columns and counts (start of a run). [fromFitness]: the fronts' fitness was counted on the
     * dataset the counts are asked for (search), so counts are decoded from it instead of scanned.
     */
    @Synchronized
    fun reset(fromFitness: Boolean = false) { columns.clear(); caches.clear(); this.fromFitness = fromFitness }

    /** tp, fp, tn, fn decoded from the rule's (support, confidence) fitness; null if it does not decode exactly. */
    private fun countsFromFitness(p: Phenotype<AttributeGene, Vec<DoubleArray>>, n: Int, positives: Int): IntArray? {
        if (!p.isEvaluated) return null
        val f = p.fitness().data()
        if (f.size < 2) return null
        val s = f[0]; val c = f[1]
        if (!(s >= 1.0 && s <= n && s == Math.rint(s)) || !c.isFinite()) return null
        val support = s.toInt()
        val tpExact = c * s
        val tp = Math.rint(tpExact).toInt()
        if (kotlin.math.abs(tpExact - tp) > 1e-6 || tp < 0 || tp > positives || support - tp > n - positives) return null
        val fp = support - tp
        return intArrayOf(tp, fp, n - positives - fp, positives - tp)
    }

    fun of(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, ds: DatasetWithHeader): Result {
        val cache = cacheOf(ds)
        val entry = synchronized(cache) {
            cache.fronts.getOrPut(front) { lazy(LazyThreadSafetyMode.SYNCHRONIZED) { compute(front, ds, cache.labels) } }
        }
        return entry.value
    }

    private fun compute(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, ds: DatasetWithHeader, labels: IntArray): Result {
        val cols = columnsOf(ds)
        val n = ds.data.size
        val m = front.size()
        val counts = Array(m) { IntArray(4) }                       // tp, fp, tn, fn
        val toScan = if (fromFitness) {
            val positives = labels.count { it == 1 }
            (0 until m).filter { i -> countsFromFitness(front[i], n, positives)?.also { counts[i] = it } == null }
        } else (0 until m).toList()
        toScan.parallelStream().forEach { i ->
            val lhs = front[i].genotype()[0] as RuleSideChromosome
            val active = lhs.filterNotNull().filter { !it.isDefault }
            val c = Array(active.size) { cols.col(active[it].attributeIndex) }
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
            counts[i][0] = tp; counts[i][1] = fp; counts[i][2] = tn; counts[i][3] = fn
        }
        val metrics = ArrayList<ConfusionMetrics>(m)
        for (i in 0 until m) {
            val tp = counts[i][0]; val fp = counts[i][1]; val tn = counts[i][2]; val fn = counts[i][3]
            val denom1 = fp + tn
            val denom2 = fn + tp
            val type1 = if (denom1 > 0) fp.toDouble() / denom1 else 0.0
            val type2 = if (denom2 > 0) fn.toDouble() / denom2 else 0.0
            val ratio = if (type2 > 0.0) type1 / type2 else Double.POSITIVE_INFINITY
            metrics += ConfusionMetrics(tp = tp, fp = fp, tn = tn, fn = fn, type1 = type1, type2 = type2, ratio = ratio)
        }
        return Result(metrics)
    }
}

/** Confusion metrics of every rule of [front] on [newDataset] (see [FrontMetrics]). */
fun toPFSeries(
    front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>?,
    seriesName: String,
    newDataset: DatasetWithHeader = datasetWithHeader,
): PFSeries {
    val r = FrontMetrics.of(front!!, newDataset)
    return PFSeries(name = seriesName, front = front, metrics = ArrayList(r.metrics))
}

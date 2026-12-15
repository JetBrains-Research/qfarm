package org.jetbrains.bio.qfarm.analyze

import org.apache.commons.math3.distribution.BinomialDistribution
import org.apache.commons.math3.distribution.HypergeometricDistribution
import org.apache.commons.math3.special.Erf
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Average ranks (1-based), like scipy.stats.rankdata. */
fun rankData(x: DoubleArray): DoubleArray {
    val idx = x.indices.sortedBy { x[it] }
    val r = DoubleArray(x.size)
    var i = 0
    while (i < idx.size) {
        var j = i
        while (j + 1 < idx.size && x[idx[j + 1]] == x[idx[i]]) j++
        val avg = (i + j) / 2.0 + 1
        for (k in i..j) r[idx[k]] = avg
        i = j + 1
    }
    return r
}

/** Population standard deviation (numpy default, ddof = 0). */
fun std(x: DoubleArray): Double {
    val m = x.average()
    return sqrt(x.sumOf { (it - m) * (it - m) } / x.size)
}

fun pearson(a: DoubleArray, b: DoubleArray): Double {
    val ma = a.average()
    val mb = b.average()
    var sab = 0.0
    var saa = 0.0
    var sbb = 0.0
    for (i in a.indices) {
        val da = a[i] - ma
        val db = b[i] - mb
        sab += da * db
        saa += da * da
        sbb += db * db
    }
    return sab / sqrt(saa * sbb)
}

/** Spearman correlation, given precomputed average ranks. */
fun spearmanFromRanks(ra: DoubleArray, rb: DoubleArray) = pearson(ra, rb)

/** Per-vector part of Kendall's tau-b: sorted distinct values, each element's index among them, and the tied pairs. */
class TauPart(x: IntArray) {
    val n = x.size
    val distinct: IntArray
    val index: IntArray
    val tiedPairs: Long
    init {
        val sorted = x.copyOf().also { it.sort() }
        var k = 0
        var ties = 0L
        var run = 0
        for (i in sorted.indices) {
            if (i == 0 || sorted[i] != sorted[i - 1]) {
                ties += run.toLong() * (run - 1) / 2
                sorted[k++] = sorted[i]
                run = 1
            } else run++
        }
        ties += run.toLong() * (run - 1) / 2
        distinct = sorted.copyOf(k)
        index = IntArray(n) { distinct.binarySearch(x[it]) }
        tiedPairs = ties
    }
}

/**
 * Kendall tau-b for integer scores (scipy.stats.kendalltau default), in O(n + U*V)
 * via the contingency table of the two score vectors.
 */
fun kendallTauB(a: IntArray, b: IntArray): Double = kendallTauB(TauPart(a), TauPart(b))

/** Tie-corrected Kendall tau-b from the per-vector parts (counts in a contingency table of the distinct values). */
fun kendallTauB(pa: TauPart, pb: TauPart): Double {
    val nu = pa.distinct.size
    val nv = pb.distinct.size
    val w = nv + 2
    val t = LongArray(nu * nv)
    val ia = pa.index
    val ib = pb.index
    for (i in 0 until pa.n) t[ia[i] * nv + ib[i]]++

    // gt[u][v] = number of pairs with row >= u and column >= v (flat, rows u..nu, columns v..nv+1)
    val gt = LongArray((nu + 1) * w)
    for (u in nu - 1 downTo 0) for (v in nv - 1 downTo 0)
        gt[u * w + v] = t[u * nv + v] + gt[(u + 1) * w + v] + gt[u * w + v + 1] - gt[(u + 1) * w + v + 1]
    var conc = 0L
    var disc = 0L
    for (u in 0 until nu) {
        val rowsBelow = gt[(u + 1) * w]
        for (v in 0 until nv) {
            val c = t[u * nv + v]
            if (c == 0L) continue
            conc += c * gt[(u + 1) * w + v + 1]
            disc += c * (rowsBelow - gt[(u + 1) * w + v])          // rows > u, column < v
        }
    }
    val n = pa.n.toLong()
    val n0 = n * (n - 1) / 2.0
    return (conc - disc) / sqrt((n0 - pa.tiedPairs) * (n0 - pb.tiedPairs))
}

fun normalSf(z: Double) = 0.5 * Erf.erfc(z / sqrt(2.0))

/** Two-sided exact binomial test with p = 0.5 (scipy.stats.binomtest). */
fun binomTestHalf(k: Int, n: Int): Double {
    if (n == 0) return 1.0
    val d = BinomialDistribution(null, n, 0.5)
    return min(1.0, 2 * d.cumulativeProbability(min(k, n - k)))
}

fun hypergeom(n: Int, ka: Int, kb: Int) = HypergeometricDistribution(null, n, ka, kb)

/** Benjamini-Hochberg q-values. */
fun bh(p: DoubleArray): DoubleArray {
    val m = p.size
    val o = p.indices.sortedBy { p[it] }
    val q = DoubleArray(m)
    var running = Double.POSITIVE_INFINITY
    for (r in m - 1 downTo 0) {
        running = min(running, p[o[r]] * m / (r + 1))
        q[o[r]] = min(running, 1.0)
    }
    return q
}

/** Mean silhouette over a full distance matrix (port of the Python helper). */
fun silhouette(d: Array<DoubleArray>, labels: IntArray): Double = silhouette(DistMatrix.of(d), labels)

/** Mean silhouette of [labels]; label p belongs to point idx[p] of [d] (all points in order without [idx]), so no sub-matrix is copied. */
fun silhouette(d: DistMatrix, labels: IntArray, idx: IntArray? = null): Double {
    val ks = labels.distinct().sorted()
    if (ks.size < 2) return Double.NaN
    val m = labels.size
    val nk = ks.size
    val ci = IntArray(m) { ks.binarySearch(labels[it]) }
    val cnt = IntArray(nk)
    for (c in ci) cnt[c]++
    // Sum of distances from each point to each cluster, reading the half matrix in storage order (pairs i < j).
    // Each point still receives its distances in ascending order of the other point, as a row-wise sum over the
    // sorted members would, so the sums are bit-identical; the zero self-distance adds nothing.
    val sums = DoubleArray(m * nk)
    for (i in 0 until m) {
        val pi = idx?.get(i) ?: i
        if (pi + 1 >= d.n) continue
        val base = d.pos(pi, pi + 1) - (pi + 1)   // position of (pi, q) is base + q for q > pi
        val ri = i * nk
        val li = ci[i]
        for (j in i + 1 until m) {
            val v = d.at(base + (idx?.get(j) ?: j))
            sums[ri + ci[j]] += v
            sums[j * nk + li] += v
        }
    }
    var total = 0.0
    for (i in 0 until m) {
        val own = ci[i]
        val nOwn = cnt[own]
        if (nOwn == 1) continue
        val a = sums[i * nk + own] / (nOwn - 1)
        var b = Double.POSITIVE_INFINITY
        for (c in 0 until nk) if (c != own) b = min(b, sums[i * nk + c] / cnt[c])
        total += if (max(a, b) > 0) (b - a) / max(a, b) else 0.0
    }
    return total / labels.size
}

/** Adjusted Rand index. */
fun ari(a: IntArray, b: IntArray): Double {
    val pairs = a.indices.groupingBy { a[it] to b[it] }.eachCount().values
    val ra = a.toList().groupingBy { it }.eachCount().values
    val rb = b.toList().groupingBy { it }.eachCount().values
    fun comb(x: Int) = x.toDouble() * (x - 1) / 2
    val sc = pairs.sumOf { comb(it) }
    val sa = ra.sumOf { comb(it) }
    val sb = rb.sumOf { comb(it) }
    val exp = sa * sb / comb(a.size)
    val den = (sa + sb) / 2 - exp
    return if (den != 0.0) (sc - exp) / den else 1.0
}

/** Euclidean distances between the rows of [z]. */
fun euclid(z: Array<DoubleArray>): Array<DoubleArray> = Array(z.size) { i ->
    DoubleArray(z.size) { j ->
        var s = 0.0
        for (c in z[i].indices) {
            val d = z[i][c] - z[j][c]
            s += d * d
        }
        sqrt(s)
    }
}

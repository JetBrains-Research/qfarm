package org.jetbrains.bio.qfarm.analyze

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Counting ranks and the half-matrix Spearman / Jaccard node distances (issue #85) are bit-identical to the former
 * implementation, kept below verbatim (oldRankData, oldSpearmanDistance, oldJaccardDistance).
 */
class NodeDistanceEquivalenceTest {

    private fun scores(r: Random, n: Int, kind: Int): IntArray = when (kind) {
        0 -> IntArray(n) { r.nextInt(0, 4) }
        1 -> IntArray(n) { if (r.nextInt(5) == 0) r.nextInt(1, 60) else 0 }
        2 -> IntArray(n) { r.nextInt(0, 300) }
        3 -> IntArray(n) { 5 }
        else -> IntArray(n) { r.nextInt(-3, 4) }
    }

    private fun same(a: Array<DoubleArray>, b: Array<DoubleArray>, what: String) {
        assertEquals(a.size, b.size, what)
        for (i in a.indices) assertEquals(a[i].map { it.toRawBits() }, b[i].map { it.toRawBits() }, "$what row $i")
    }

    @Test
    fun `ranks and node distances are bit-identical`() {
        val r = Random(85)
        var cases = 0
        for (n in listOf(1, 2, 5, 40, 500, 5000, 23425)) for (m in listOf(1, 2, 7, 30)) repeat(if (n > 5000) 1 else 3) {
            val x = List(m) { scores(r, n, r.nextInt(5)) }
            x.forEach { v -> assertEquals(oldRankData(DoubleArray(v.size) { v[it].toDouble() }).map { it.toRawBits() }, rankInts(v).map { it.toRawBits() }, "ranks n=$n") }
            same(oldSpearmanDistance(x.map { v -> DoubleArray(v.size) { v[it].toDouble() } }), spearmanDistance(x), "spearman n=$n m=$m")
            val thr = x.map { v -> v.maxOrNull()!!.coerceAtLeast(1) / 2 }
            val f = x.mapIndexed { j, v -> BooleanArray(v.size) { v[it] >= thr[j] } }
            same(oldJaccardDistance(f), jaccardDistance(f), "jaccard n=$n m=$m")
            cases++
        }
        println("node distance cases identical: $cases")
    }
}

// ---------------------------------------------------------------------------- former implementation, verbatim

private fun oldRankData(x: DoubleArray): DoubleArray {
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

private fun oldJaccardDistance(f: List<BooleanArray>): Array<DoubleArray> {
    val s = f.map { v -> v.count { it } }
    return Array(f.size) { i ->
        DoubleArray(f.size) { j ->
            if (i == j) 0.0 else {
                val inter = f[i].indices.count { f[i][it] && f[j][it] }
                val union = s[i] + s[j] - inter
                1 - if (union > 0) inter.toDouble() / union else 0.0
            }
        }
    }
}

private fun oldSpearmanDistance(x: List<DoubleArray>): Array<DoubleArray> {
    val r = x.map { v ->
        val rk = oldRankData(v)
        val m = rk.average()
        DoubleArray(rk.size) { rk[it] - m }
    }
    val norm = r.map { v -> sqrt(v.sumOf { it * it }) }
    return Array(x.size) { i ->
        DoubleArray(x.size) { j ->
            if (i == j) 0.0 else {
                val c = r[i].indices.sumOf { r[i][it] * r[j][it] } / (norm[i] * norm[j])
                (1 - if (c.isNaN()) 0.0 else c).coerceIn(0.0, 2.0)
            }
        }
    }
}

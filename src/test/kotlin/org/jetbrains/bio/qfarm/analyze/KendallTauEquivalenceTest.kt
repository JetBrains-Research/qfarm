package org.jetbrains.bio.qfarm.analyze

import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The primitive Kendall tau-b with per-vector parts and the primitive tie counts (issue #84) give bit-identical
 * results to the former implementation, kept below verbatim (oldKendallTauB, oldTieCounts).
 */
class KendallTauEquivalenceTest {

    /** Integer score vectors like analyze's node scores: rule counts with many ties, a few levels, zeros, constants. */
    private fun scores(r: Random, n: Int, kind: Int): IntArray = when (kind) {
        0 -> IntArray(n) { r.nextInt(0, 4) }
        1 -> IntArray(n) { if (r.nextInt(5) == 0) r.nextInt(1, 60) else 0 }
        2 -> IntArray(n) { r.nextInt(0, 300) }
        3 -> IntArray(n) { 7 }
        4 -> IntArray(n) { r.nextInt(-5, 6) }
        else -> IntArray(n) { it % 3 }
    }

    @Test
    fun `tau and tie counts are bit-identical`() {
        val r = Random(84)
        var cases = 0
        for (n in listOf(0, 1, 2, 3, 4, 7, 50, 333, 2000, 23425)) for (ka in 0..5) for (kb in 0..5) repeat(if (n > 2000) 1 else 3) {
            val a = scores(r, n, ka)
            val b = if (r.nextInt(6) == 0) a.copyOf() else scores(r, n, kb)
            assertEquals(oldKendallTauB(a, b).toRawBits(), kendallTauB(a, b).toRawBits(), "tau n=$n kinds=$ka,$kb")
            assertEquals(oldKendallTauB(a, b).toRawBits(), kendallTauB(TauPart(a), TauPart(b)).toRawBits(), "tau parts n=$n")
            assertEquals(oldTieCounts(a), tieCounts(a), "ties n=$n kind=$ka")
            cases++
        }
        println("tau cases identical: $cases")
    }
}

// ---------------------------------------------------------------------------- former implementation, verbatim

private fun oldTieCounts(x: IntArray) = x.toList().groupingBy { it }.eachCount().values.map { it.toDouble() }

private fun oldKendallTauB(a: IntArray, b: IntArray): Double {
    val ua = a.distinct().sorted()
    val ub = b.distinct().sorted()
    val ia = ua.withIndex().associate { (i, v) -> v to i }
    val ib = ub.withIndex().associate { (i, v) -> v to i }
    val nu = ua.size
    val nv = ub.size
    val t = Array(nu) { LongArray(nv) }
    for (i in a.indices) t[ia[a[i]]!!][ib[b[i]]!!]++

    // above[u][v] = number of pairs with row > u and column > v; below: row > u, column < v
    val gt = Array(nu + 1) { LongArray(nv + 2) }
    for (u in nu - 1 downTo 0) for (v in nv - 1 downTo 0)
        gt[u][v] = t[u][v] + gt[u + 1][v] + gt[u][v + 1] - gt[u + 1][v + 1]
    var conc = 0L
    var disc = 0L
    for (u in 0 until nu) for (v in 0 until nv) {
        val c = t[u][v]
        if (c == 0L) continue
        conc += c * gt[u + 1][v + 1]
        val rowsBelow = gt[u + 1][0]
        val lessEq = rowsBelow - gt[u + 1][v]          // rows > u, column < v
        disc += c * lessEq
    }
    val n = a.size.toLong()
    val n0 = n * (n - 1) / 2.0
    val n1 = a.asIterable().groupingBy { it }.eachCount().values.sumOf { it.toLong() * (it - 1) / 2 }
    val n2 = b.asIterable().groupingBy { it }.eachCount().values.sumOf { it.toLong() * (it - 1) / 2 }
    return (conc - disc) / sqrt((n0 - n1) * (n0 - n2))
}

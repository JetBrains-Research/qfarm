package org.jetbrains.bio.qfarm.evaluation

import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * kd-tree counts (contiguous leaf coordinates, explicit-stack walks; issue #29) equal a plain count over all rows:
 * support, positives, the weighted positives of the online epochs, and the early support decision, for several
 * leaf sizes, with and without tied values. (Bit-identity with the former recursive walks was checked on 11.5 million
 * calls of real runs; the summation order of the weighted counts is unchanged.)
 */
class KdTreeCountsTest {

    private val nAttr = 4                                   // attributes 0..2, 3 = RHS

    @Test
    fun countsEqualAPlainCount() {
        var boxes = 0
        for (n in listOf(1, 33, 1000, 10_000)) for (ties in listOf(false, true)) for (leaf in listOf(1, 8, 32)) {
            val r = Random(n * 31 + leaf + if (ties) 7 else 0)
            val data = List(n) { DoubleArray(nAttr) { j -> if (j == 3) 0.0 else if (ties) r.nextInt(11) * 0.1 else r.nextDouble() } }
            val labels = IntArray(n) { if (r.nextDouble() < 0.3) 1 else 0 }
            val ds = DatasetWithHeader(List(nAttr) { "a$it" }, data, labels)
            val sorted = computeSortedColumns(ds.data)
            val o = CountingKdTreeOracle.fromDataset(ds, listOf(0, 1, 2), computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = leaf)
            val w = DoubleArray(n) { 0.1 + r.nextDouble() * 3 }
            repeat(300) {
                val qMin = DoubleArray(3); val qMax = DoubleArray(3)
                for (d in 0 until 3) {
                    val x = r.nextDouble(); val y = r.nextDouble()
                    when (r.nextInt(4)) {
                        0 -> { qMin[d] = -1.0; qMax[d] = 2.0 }
                        1 -> { qMin[d] = min(x, y); qMax[d] = max(x, y) }
                        2 -> { val v = r.nextInt(11) * 0.1; qMin[d] = v; qMax[d] = v }       // a single tied value
                        else -> { qMin[d] = x * 0.3; qMax[d] = 2.0 }
                    }
                }
                var sup = 0; var pos = 0; var wpos = 0.0
                for (i in 0 until n) {
                    var inside = true
                    for (d in 0 until 3) if (data[i][d] < qMin[d] || data[i][d] > qMax[d]) { inside = false; break }
                    if (inside) { sup++; if (labels[i] == 1) { pos++; wpos += w[i] } }
                }
                assertEquals(KdCountResult(sup, pos), o.countRange(qMin, qMax), "n=$n ties=$ties leaf=$leaf")
                assertEquals(sup, o.supportRange(qMin, qMax))
                for ((lo, hi) in listOf(1 to n, 1 to max(1, n - 1), n / 4 to n, max(1, n / 2) to max(1, n / 2)))
                    assertEquals(sup in lo..hi, o.supportWithinBox(qMin, qMax, lo, hi))
                o.setPositiveWeights(w)
                val cw = o.countRangeWeighted(qMin, qMax)
                assertEquals(sup, cw.support); assertEquals(pos, cw.positiveSupport)
                assertTrue(abs(cw.weightedPositives - wpos) <= 1e-9 * max(1.0, wpos), "weighted ${cw.weightedPositives} vs $wpos")
                o.setPositiveWeights(null)
                val c1 = o.countRangeWeighted(qMin, qMax)
                assertEquals(pos.toDouble(), c1.weightedPositives)
                boxes++
            }
            o.close()
        }
        println("kd-tree counts equal a plain count for $boxes boxes")
    }
}

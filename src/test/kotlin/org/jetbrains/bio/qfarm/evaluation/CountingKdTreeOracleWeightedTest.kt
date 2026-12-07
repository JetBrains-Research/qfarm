package org.jetbrains.bio.qfarm.evaluation

import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class CountingKdTreeOracleWeightedTest {

    private fun dataset(n: Int, seed: Int): DatasetWithHeader {
        val r = Random(seed)
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextInt(5).toDouble(), r.nextDouble() * 10, 0.0) }
        val labels = IntArray(n) { if (r.nextDouble() < 0.3) 1 else 0 }
        return DatasetWithHeader(listOf("a", "b", "c", "y"), data, labels)
    }

    @Test
    fun `weighted counts match a linear scan for random boxes and weights`() {
        val ds = dataset(700, 1)
        val sorted = computeSortedColumns(ds.data)
        val attrs = listOf(0, 1, 2)
        val r = Random(2)
        CountingKdTreeOracle.fromDataset(ds, attrs, computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = 8).use { oracle ->
            val w = DoubleArray(ds.data.size) { r.nextDouble() }
            oracle.setPositiveWeights(w)
            repeat(200) {
                val lo = DoubleArray(3); val hi = DoubleArray(3)
                for (j in 0 until 3) {
                    val col = sorted[attrs[j]]
                    val a = col[r.nextInt(col.size)]; val b = col[r.nextInt(col.size)]
                    lo[j] = minOf(a, b); hi[j] = maxOf(a, b)
                }
                var s = 0; var p = 0; var wp = 0.0
                for ((i, row) in ds.data.withIndex()) {
                    if ((0 until 3).all { row[attrs[it]] in lo[it]..hi[it] }) {
                        s++
                        if (ds.labels[i] == 1) { p++; wp += w[i] }
                    }
                }
                val got = oracle.countRangeWeighted(lo, hi)
                assertEquals(s, got.support)
                assertEquals(p, got.positiveSupport)
                assertEquals(wp, got.weightedPositives, 1e-9)
                assertEquals(oracle.countRange(lo, hi).support, got.support)
            }
        }
    }

    @Test
    fun `without weights the weighted positives equal the positives`() {
        val ds = dataset(400, 3)
        val sorted = computeSortedColumns(ds.data)
        CountingKdTreeOracle.fromDataset(ds, listOf(0, 2), computeBoundsFromSorted(sorted), detectDiscreteColumns(sorted), leafSize = 4).use { oracle ->
            oracle.setPositiveWeights(DoubleArray(ds.data.size) { 0.5 })
            oracle.setPositiveWeights(null)
            val lo = doubleArrayOf(0.2, 1.0); val hi = doubleArrayOf(0.8, 7.0)
            val got = oracle.countRangeWeighted(lo, hi)
            assertEquals(got.positiveSupport.toDouble(), got.weightedPositives, 1e-12)
            assertEquals(got.support.toDouble(), got.weightedSupport, 1e-12)
        }
    }
}

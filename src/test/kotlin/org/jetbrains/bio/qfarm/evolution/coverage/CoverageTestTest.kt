package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.util.computeSortedColumns
import java.util.BitSet
import java.util.SplittableRandom
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CoverageTestTest {

    @Test
    fun `wilson lower bound is below the rate and grows with the sample size`() {
        val small = wilsonLower(6.0, 10.0, 1.645)
        val large = wilsonLower(600.0, 1000.0, 1.645)
        assertTrue(small < 0.6 && large < 0.6 && small < large)
        assertEquals(0.0, wilsonLower(0.0, 0.0, 1.645))
    }

    @Test
    fun `explained-ness is relative to the strongest rule`() {
        val rows = 100
        val strong = BitSet().apply { set(0, 30) }
        val weak = BitSet().apply { set(30, 60) }
        val rules = listOf(AcceptedRule(strong, 30, 27, 1), AcceptedRule(weak, 30, 15, 1))
        val e = explainedness(rules, rows, base = 0.2, z = 1.645)
        assertEquals(1.0, e[0], 1e-12)
        assertTrue(e[40] > 0.0 && e[40] < 1.0)
        assertEquals(0.0, e[80])
        // no rule beats the base rate: nothing counts as explained
        val none = explainedness(listOf(AcceptedRule(weak, 30, 5, 1)), rows, base = 0.2, z = 1.645)
        assertTrue(none.all { it == 0.0 })
    }

    @Test
    fun `percentile grid gives equal-count bins and keeps ties together`() {
        val data = List(1000) { doubleArrayOf(it.toDouble(), (it / 250).toDouble()) }
        val sorted = computeSortedColumns(data)
        val g = PercentileGrid(data, listOf(0), sorted, 10)
        val counts = IntArray(10); for (r in data.indices) counts[g.cellOfRow[r]]++
        assertTrue(counts.all { it == 100 })
        val g2 = PercentileGrid(data, listOf(1), sorted, 8)
        for (r in data.indices) assertEquals(g2.cellOfRow[(r / 250) * 250], g2.cellOfRow[r])
    }

    private fun twoBlobs(n: Int, seed: Int): Pair<List<DoubleArray>, IntArray> {
        val r = Random(seed)
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble()) }
        val labels = IntArray(n) { i ->
            val (x, y) = data[i][0] to data[i][1]
            val p = 0.08 + 0.55 * exp(-((x - 0.25) * (x - 0.25) + (y - 0.25) * (y - 0.25)) / 0.01) +
                    0.55 * exp(-((x - 0.75) * (x - 0.75) + (y - 0.7) * (y - 0.7)) / 0.01)
            if (r.nextDouble() < p) 1 else 0
        }
        return data to labels
    }

    /** Every row inside a box counts as explained, as [explainedness] does for rows covered by a strong rule. */
    private fun explainedInside(data: List<DoubleArray>, @Suppress("UNUSED_PARAMETER") labels: IntArray, boxes: List<DoubleArray>): DoubleArray =
        DoubleArray(data.size) { i ->
            if (boxes.any { b -> data[i][0] in b[0]..b[1] && data[i][1] in b[2]..b[3] }) 1.0 else 0.0
        }

    @Test
    fun `the test finds the region left uncovered and points to it`() {
        val (data, labels) = twoBlobs(3000, 1)
        val grid = PercentileGrid(data, listOf(0, 1), computeSortedColumns(data), PercentileGrid.bins(3000, 2, 8, 4, 20))
        val e = explainedInside(data, labels, listOf(doubleArrayOf(0.1, 0.4, 0.1, 0.4)))
        val res = coverageTest(grid, labels, e, 0.5, 1.645, 19, SplittableRandom(3))
        assertTrue(res.go, "second blob not found: $res")
        val box = res.box!!
        assertTrue(box[0].first < 0.75 && box[0].second > 0.75 && box[1].first < 0.7 && box[1].second > 0.7, "box misses the second blob: $box")
    }

    @Test
    fun `nothing is left once both regions are explained`() {
        val (data, labels) = twoBlobs(3000, 2)
        val grid = PercentileGrid(data, listOf(0, 1), computeSortedColumns(data), PercentileGrid.bins(3000, 2, 8, 4, 20))
        // boxes reaching well past each blob (its rate is back at the base rate 0.2 from the centre)
        val e = explainedInside(data, labels, listOf(doubleArrayOf(0.0, 0.5, 0.0, 0.5), doubleArrayOf(0.5, 1.0, 0.45, 0.95)))
        assertFalse(coverageTest(grid, labels, e, 0.5, 1.645, 19, SplittableRandom(4)).go)
    }

    @Test
    fun `on pure noise the test rarely fires`() {
        var fired = 0
        repeat(40) { s ->
            val r = Random(100 + s)
            val data = List(2000) { doubleArrayOf(r.nextDouble(), r.nextDouble()) }
            val labels = IntArray(2000) { if (r.nextDouble() < 0.2) 1 else 0 }
            val grid = PercentileGrid(data, listOf(0, 1), computeSortedColumns(data), PercentileGrid.bins(2000, 2, 8, 4, 20))
            if (coverageTest(grid, labels, DoubleArray(2000), 0.5, 1.645, 19, SplittableRandom(s.toLong())).go) fired++
        }
        assertTrue(fired <= 6, "fired on noise $fired of 40 times (5 % expected)")
    }
}

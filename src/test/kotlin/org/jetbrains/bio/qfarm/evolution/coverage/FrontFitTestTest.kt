package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.util.computeSortedColumns
import java.util.BitSet
import java.util.SplittableRandom
import kotlin.math.exp
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrontFitTestTest {

    private fun rule(data: List<DoubleArray>, labels: IntArray, box: DoubleArray): AcceptedRule {
        val mask = BitSet()
        for (i in data.indices) {
            val inside = (data[0].indices).all { j -> j * 2 + 1 >= box.size || data[i][j] in box[2 * j]..box[2 * j + 1] }
            if (inside) mask.set(i)
        }
        var pos = 0
        var r = mask.nextSetBit(0)
        while (r >= 0) { if (labels[r] == 1) pos++; r = mask.nextSetBit(r + 1) }
        return AcceptedRule(mask, mask.cardinality(), pos, 1)
    }

    private fun blobs(n: Int, seed: Int): Pair<List<DoubleArray>, IntArray> {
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

    private fun run(data: List<DoubleArray>, labels: IntArray, rules: List<AcceptedRule>, seed: Long): CoverageResult {
        val n = data.size
        val base = labels.count { it == 1 }.toDouble() / n
        val grid = PercentileGrid(data, data[0].indices.toList(), computeSortedColumns(data), PercentileGrid.bins(n, data[0].size, 8, 4, 20))
        return frontFitTest(grid, labels, frontPredictions(rules, n, base), base, 1.645, 19, SplittableRandom(seed))
    }

    @Test
    fun `finds the blob that no rule covers`() {
        val (data, labels) = blobs(3000, 1)
        val rules = listOf(rule(data, labels, doubleArrayOf(0.1, 0.4, 0.1, 0.4)), rule(data, labels, doubleArrayOf(0.15, 0.35, 0.15, 0.35)))
        val res = run(data, labels, rules, 3)
        assertTrue(res.go, "second blob not found: $res")
        val box = res.box!!
        assertTrue(box[0].first < 0.75 && box[0].second > 0.75 && box[1].first < 0.7 && box[1].second > 0.7, "box misses the second blob: $box")
    }

    @Test
    fun `nothing is left when rules cover both blobs`() {
        val (data, labels) = blobs(3000, 2)
        val rules = listOf(
            rule(data, labels, doubleArrayOf(0.1, 0.4, 0.1, 0.4)), rule(data, labels, doubleArrayOf(0.17, 0.33, 0.17, 0.33)),
            rule(data, labels, doubleArrayOf(0.6, 0.9, 0.55, 0.85)), rule(data, labels, doubleArrayOf(0.67, 0.83, 0.62, 0.78)))
        assertFalse(run(data, labels, rules, 4).go)
    }

    @Test
    fun `a graded edge that a wide rule predicts is not flagged`() {
        // rate rises linearly with x; nested rules [t, 1] for several t describe it
        val r = Random(5)
        val data = List(3000) { doubleArrayOf(r.nextDouble()) }
        val labels = IntArray(3000) { if (r.nextDouble() < 0.6 * data[it][0]) 1 else 0 }
        val rules = listOf(0.3, 0.5, 0.65, 0.8, 0.9).map { t -> rule(data, labels, doubleArrayOf(t, 1.0)) }
        var fired = 0
        repeat(10) { s -> if (run(data, labels, rules, s.toLong()).go) fired++ }
        assertTrue(fired <= 2, "fired $fired of 10 times on a fully described monotone signal")
    }

    @Test
    fun `on pure noise with no rules it rarely fires`() {
        var fired = 0
        repeat(40) { s ->
            val r = Random(200 + s)
            val data = List(2000) { doubleArrayOf(r.nextDouble(), r.nextDouble()) }
            val labels = IntArray(2000) { if (r.nextDouble() < 0.2) 1 else 0 }
            if (run(data, labels, emptyList(), s.toLong()).go) fired++
        }
        assertTrue(fired <= 6, "fired on noise $fired of 40 times (5 % expected)")
    }
}

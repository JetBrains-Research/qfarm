package org.jetbrains.bio.qfarm.evaluation.scan

import org.jetbrains.bio.qfarm.evaluation.random.buildWindowSizes
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.params.CheapScanParams
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import java.util.BitSet
import java.util.SplittableRandom
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CheapScanTest {

    /** Columns 0..d-1 are attributes, the last column is the RHS (unused by the scan). */
    private fun env(data: List<DoubleArray>, labels: IntArray): EvolutionEnvironment {
        val header = data[0].indices.map { "c$it" }
        val sorted = computeSortedColumns(data)
        return EvolutionEnvironment(
            datasetWithHeader = DatasetWithHeader(header, data, labels),
            columnNames = header,
            sortedColumns = sorted,
            bounds = computeBoundsFromSorted(sorted),
            percentileProvider = SortedColumnsPercentileProvider(sorted),
            discreteInfo = detectDiscreteColumns(sorted, maxDistinct = 16),
            rightAttrIndex = data[0].size - 1
        )
    }

    private fun scanner(e: EvolutionEnvironment, params: CheapScanParams = CheapScanParams(maxBoxes = 100_000), epochs: Int = 1) =
        CheapScan(e, ColumnOrders(e.datasetWithHeader.data), params, MultimodalityParams(cheapMaxEpochs = epochs), FinalFrontParams())

    private fun randomData(n: Int, seed: Long, levels: Int?): Pair<List<DoubleArray>, IntArray> {
        val r = SplittableRandom(seed)
        val data = List(n) {
            doubleArrayOf(if (levels == null) r.nextDouble() else r.nextInt(levels).toDouble(), r.nextDouble(), r.nextInt(4).toDouble(), 0.0)
        }
        val labels = IntArray(n) { if (r.nextDouble() < 0.3) 1 else 0 }
        return data to labels
    }

    /** Rows inside a box with the rules' test: closed intervals widened by 1e-6. */
    private fun rowsInside(data: List<DoubleArray>, box: ScanBox): List<Int> = data.indices.filter { r ->
        box.attributes.indices.all { i -> data[r][box.attributes[i]] in (box.lo[i] - 1e-6)..(box.hi[i] + 1e-6) }
    }

    private fun assertExact(data: List<DoubleArray>, labels: IntArray, boxes: List<ScanBox>) {
        for (b in boxes) {
            val rows = rowsInside(data, b)
            assertEquals(b.support, rows.size, "support")
            assertEquals(b.positives, rows.count { labels[it] == 1 }, "positives")
            assertEquals(BitSet().apply { rows.forEach { set(it) } }, b.rows, "rows")
        }
    }

    /** The scan's reduction: best positives per support, one per window-size bin (highest confidence), Pareto set. */
    private fun reduce(points: Collection<Pair<Int, Int>>, n: Int): Set<Pair<Int, Int>> {
        val cap = min(hp.maxSupport, n)
        val best = HashMap<Int, Int>()
        for ((s, p) in points) if (p > (best[s] ?: -1)) best[s] = p
        val reps = ArrayList<Pair<Int, Int>>()
        var prev = 0
        for (cut in buildWindowSizes(hp.minSupport, cap, n)) {
            val top = min(cut, cap)
            ((prev + 1)..top).mapNotNull { s -> best[s]?.let { s to it } }.maxByOrNull { it.second.toDouble() / it.first }?.let { reps += it }
            prev = top
            if (prev >= cap) break
        }
        for (s in (prev + 1)..cap) best[s]?.let { reps += s to it }
        fun conf(p: Pair<Int, Int>) = p.second.toDouble() / p.first
        return reps.filter { p -> reps.none { q -> q != p && q.first >= p.first && conf(q) >= conf(p) && (q.first > p.first || conf(q) > conf(p)) } }.toSet()
    }

    @Test
    fun `depth 1 with few values reduces every window of whole value groups`() {
        for (seed in 1L..5L) {
            val (data, labels) = randomData(400, seed, levels = 7)
            val e = env(data, labels)
            val result = scanner(e).scan(listOf(0), null)
            assertExact(data, labels, result.boxes)
            val values = data.map { it[0] }.distinct().sorted()
            val windows = ArrayList<Pair<Int, Int>>()
            for (i in values.indices) for (j in i until values.size) {
                val rows = data.indices.filter { data[it][0] in values[i]..values[j] }
                windows += rows.size to rows.count { labels[it] == 1 }
            }
            assertEquals(reduce(windows, data.size), result.boxes.map { it.support to it.positives }.toSet(), "seed $seed")
        }
    }

    @Test
    fun `depth 1 on distinct values reduces every window of rows`() {
        for (seed in 1L..3L) {
            val (data, labels) = randomData(400, seed, levels = null)     // sizes 1..400 are all window sizes
            val e = env(data, labels)
            val result = scanner(e).scan(listOf(0), null)
            assertExact(data, labels, result.boxes)
            val order = data.indices.sortedBy { data[it][0] }
            val windows = ArrayList<Pair<Int, Int>>()
            for (i in order.indices) { var p = 0; for (j in i until order.size) { p += labels[order[j]]; windows += (j - i + 1) to p } }
            assertEquals(reduce(windows, data.size), result.boxes.map { it.support to it.positives }.toSet(), "seed $seed")
        }
    }

    @Test
    fun `depth 2 grid reduces every box of the grid`() {
        for (seed in 1L..3L) {
            val (data, labels) = randomData(600, seed, levels = 5)
            val e = env(data, labels)
            val s = scanner(e, CheapScanParams(parentRules = 0, maxBoxes = 100_000))
            val result = s.scan(listOf(0, 1), null)
            assertExact(data, labels, result.boxes)
            val k = s.gridBins(2)
            val n = data.size
            fun binsOf(attr: Int): IntArray {
                val order = data.indices.sortedWith(compareBy({ data[it][attr] }, { it }))
                val bin = IntArray(n)
                var p = 0
                while (p < n) {
                    var q = p + 1
                    while (q < n && data[order[q]][attr] == data[order[p]][attr]) q++
                    for (i in p until q) bin[order[i]] = min(k - 1, (p.toLong() * k / n).toInt())
                    p = q
                }
                return bin
            }
            val b0 = binsOf(0); val b1 = binsOf(1)
            val boxes = ArrayList<Pair<Int, Int>>()
            for (l0 in 0 until k) for (h0 in l0 until k) for (l1 in 0 until k) for (h1 in l1 until k) {
                val rows = (0 until n).filter { b0[it] in l0..h0 && b1[it] in l1..h1 }
                if (rows.isNotEmpty()) boxes += rows.size to rows.count { labels[it] == 1 }
            }
            assertEquals(reduce(boxes, n), result.boxes.map { it.support to it.positives }.toSet(), "seed $seed")
        }
    }

    @Test
    fun `depth 2 windows inside a parent rule reach edges the grid cannot`() {
        val r = SplittableRandom(5)
        val n = 10000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0) }
        // positives: a band of the parent attribute and a window of the new one, edges off the grid's 0.05 bins
        val labels = IntArray(n) { val x = data[it]; if (x[0] in 0.213..0.287 && x[1] in 0.523..0.607) 1 else if (r.nextDouble() < 0.05) 1 else 0 }
        val e = env(data, labels)
        val parentRows = BitSet().apply { for (i in 0 until n) if (data[i][0] in 0.213..0.287) set(i) }
        val parent = ParentRules(
            attributes = intArrayOf(0),
            lo = arrayOf(doubleArrayOf(0.213)), hi = arrayOf(doubleArrayOf(0.287)),
            pLo = arrayOf(doubleArrayOf(0.213)), pHi = arrayOf(doubleArrayOf(0.287)),
            rows = listOf(parentRows), support = intArrayOf(parentRows.cardinality()),
            positives = intArrayOf((0 until n).count { parentRows[it] && labels[it] == 1 }), epochs = intArrayOf(1)
        )
        fun bestConf(boxes: List<ScanBox>) = boxes.filter { it.support >= 30 }.maxOf { it.confidence }
        val withWindows = scanner(e).scan(listOf(0, 1), parent)
        val gridOnly = scanner(e, CheapScanParams(parentRules = 0, maxBoxes = 100_000)).scan(listOf(0, 1), parent)
        assertExact(data, labels, withWindows.boxes)
        assertTrue(bestConf(withWindows.boxes) > 0.95, "windows: ${bestConf(withWindows.boxes)}")
        assertTrue(bestConf(gridOnly.boxes) < bestConf(withWindows.boxes), "grid ${bestConf(gridOnly.boxes)}")
    }

    @Test
    fun `a second scan epoch finds the other end of a U-shaped attribute`() {
        val r = SplittableRandom(3)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), 0.0) }
        // the low end a bit stronger than the high end, so that epoch 1 settles on the low end
        val labels = IntArray(n) {
            val x = data[it][0]
            val p = when { x < 0.15 -> 0.9; x > 0.85 -> 0.8; else -> 0.05 }
            if (r.nextDouble() < p) 1 else 0
        }
        val e = env(data, labels)
        val one = scanner(e, epochs = 1).scan(listOf(0), null)
        val two = scanner(e, epochs = 2).scan(listOf(0), null)
        assertExact(data, labels, two.boxes)
        assertEquals(2, two.epochs.epochsKept, "epochs: ${two.epochs}")
        val later = two.boxes.filter { it.epoch == 2 }
        assertTrue(later.isNotEmpty())
        val firstSide = two.boxes.filter { it.epoch == 1 && it.confidence > 0.6 }.all { it.hi[0] < 0.5 }
        val secondSide = later.filter { it.confidence > 0.6 }.all { it.lo[0] > 0.5 }
        assertTrue(firstSide && secondSide, "epoch 1 low end, epoch 2 high end")
        assertTrue(two.auc > one.auc, "auc two epochs ${two.auc} > one ${one.auc}")
    }

    @Test
    fun `boxes are capped at maxBoxes, both ends of the staircase kept`() {
        val (data, labels) = randomData(2000, 4, levels = null)
        val e = env(data, labels)
        val all = scanner(e).scan(listOf(0), null).boxes
        val capped = scanner(e, CheapScanParams(maxBoxes = 10)).scan(listOf(0), null).boxes
        assertTrue(all.size > 10)
        assertEquals(10, capped.size)
        assertEquals(all.first().support, capped.first().support)
        assertEquals(all.last().support, capped.last().support)
    }

    @Test
    fun `a box becomes a valid seed with its exact bounds`() {
        val (data, labels) = randomData(500, 9, levels = null)
        val e = env(data, labels)
        val result = scanner(e, CheapScanParams(parentRules = 0, maxBoxes = 100_000)).scan(listOf(0, 1), null)
        val cfg = RuleInitConfig(rightAttrIndex = 3, bounds = e.bounds, percentile = e.percentileProvider, fixedAttributes = listOf(0, 1))
        var seeds = 0
        for (b in result.boxes) {
            val g = CheapScan.seedGenotype(b, cfg) ?: continue
            seeds++
            val lhs = g[0]
            for (i in 0 until lhs.length()) {
                val gene = lhs[i]
                val j = b.attributes.indexOf(gene.attributeIndex)
                assertEquals(b.lo[j], gene.lowerBound)
                assertEquals(b.hi[j], gene.upperBound)
                assertEquals(b.lo[j], e.percentileProvider.value(gene.attributeIndex, gene.pLeft), 1e-12)
                assertEquals(b.hi[j], e.percentileProvider.value(gene.attributeIndex, gene.pRight), 1e-12)
            }
        }
        assertNotNull(result.boxes.firstOrNull())
        assertTrue(seeds > 0)
    }
}

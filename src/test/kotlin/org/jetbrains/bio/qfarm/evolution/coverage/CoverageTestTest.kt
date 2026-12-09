package org.jetbrains.bio.qfarm.evolution.coverage

import org.jetbrains.bio.qfarm.util.computeSortedColumns
import java.util.BitSet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Building blocks of the coverage test (the front-fit test itself: FrontFitTestTest). */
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
}

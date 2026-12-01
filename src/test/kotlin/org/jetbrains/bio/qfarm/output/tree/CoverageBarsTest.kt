package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.compare.decodeBar
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CoverageBarsTest {

    /** 40% zeros, then 30% fives, then 30% nines. */
    private val tied = DoubleArray(10) { if (it < 4) 0.0 else if (it < 7) 5.0 else 9.0 }

    private val distinct = DoubleArray(10) { it.toDouble() }

    @Test
    fun `a bound inside a run of equal values covers the whole run`() {
        // A (5%, 10%) condition interpolates to [0.0, 0.0], which selects every zero row.
        assertEquals(0.0 to 40.0, coveredPercentRange(tied, 0.0, 0.0))
        assertEquals(40.0 to 70.0, coveredPercentRange(tied, 5.0, 5.0))
        assertEquals(0.0 to 70.0, coveredPercentRange(tied, 0.0, 5.0))
    }

    @Test
    fun `bounds between two runs do not pull in the neighbouring rows`() {
        // Interpolated bounds that fall in the gap select only what lies strictly inside.
        assertEquals(40.0 to 70.0, coveredPercentRange(tied, 2.5, 7.0))
        assertEquals(40.0 to 40.0, coveredPercentRange(tied, 1.0, 4.0))
    }

    @Test
    fun `without ties the range is the plain rank range`() {
        assertEquals(0.0 to 100.0, coveredPercentRange(distinct, 0.0, 9.0))
        assertEquals(30.0 to 60.0, coveredPercentRange(distinct, 3.0, 5.0))
        // An interpolated bound rounds outwards to the rows it really covers.
        assertEquals(30.0 to 60.0, coveredPercentRange(distinct, 2.5, 5.5))
    }

    @Test
    fun `bars mark the bins the intervals cover`() {
        // 20 bins over 0..100%, so 0..40% reaches into the first nine and leaves the rest empty.
        val bar = decodeBar(buildCoverageBars(listOf(Interval("a", 0.0, 40.0))).getValue("a"))

        assertEquals(20, bar.size)
        assertTrue(bar.take(9).all { it > 0 }, "covered bins are filled: ${bar.toList()}")
        assertTrue(bar.drop(9).all { it == 0 }, "bins past 40% stay empty: ${bar.toList()}")
    }
}

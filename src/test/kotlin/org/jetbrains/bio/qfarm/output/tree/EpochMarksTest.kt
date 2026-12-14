package org.jetbrains.bio.qfarm.output.tree

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Epoch marks of the coverage bars: shares per bin, colour mixing, coloured labels. */
class EpochMarksTest {

    @Test
    fun sharesFollowTheEpochsCoveringEachBin() {
        // epoch 1 covers 0..50%, epoch 2 covers 50..100%, both cover 40..60%
        val iv = listOf(Interval("x", 0.0, 50.0, 1), Interval("x", 50.0, 100.0, 2), Interval("x", 40.0, 60.0, 2))
        val sh = coverageEpochShares(iv, bins = 10).getValue("x")
        assertEquals(10, sh.size)
        assertContentEquals(doubleArrayOf(1.0, 0.0), sh[0])
        assertContentEquals(doubleArrayOf(0.0, 1.0), sh[9])
        assertTrue(sh[4][0] > 0.0 && sh[4][1] > 0.0, "bin 40-50% is covered by both epochs")
        sh.forEach { assertEquals(1.0, it.sum(), 1e-12) }
    }

    @Test
    fun singleEpochGetsItsColourAndMixesBlend() {
        assertContentEquals(intArrayOf(0, 135, 255), EpochColors.mix(doubleArrayOf(1.0, 0.0)))
        assertContentEquals(intArrayOf(215, 0, 0), EpochColors.mix(doubleArrayOf(0.0, 1.0)))
        assertContentEquals(intArrayOf(108, 68, 128), EpochColors.mix(doubleArrayOf(0.5, 0.5)))
        assertNull(EpochColors.mix(doubleArrayOf(0.0, 0.0)))
        assertEquals(33, EpochColors.xterm256(intArrayOf(0, 135, 255)))
        assertEquals(160, EpochColors.xterm256(intArrayOf(215, 0, 0)))
    }

    @Test
    fun colouredLabelKeepsTheTextAndLeavesPlainLabelsAlone() {
        val label = "x:\n|█▄ |"
        assertEquals(label, EpochColors.colorLabel(label, null))
        val shares = mapOf("x" to listOf(doubleArrayOf(1.0, 0.0), doubleArrayOf(0.0, 1.0), doubleArrayOf(0.0, 0.0)))
        val colored = EpochColors.colorLabel(label, shares)!!
        assertEquals(label, colored.replace(Regex("\u001B\\[[0-9;]*m"), ""), "only colour codes are added")
        assertTrue(colored.contains("\u001B[38;5;33m█") && colored.contains("\u001B[38;5;160m▄"))
    }
}

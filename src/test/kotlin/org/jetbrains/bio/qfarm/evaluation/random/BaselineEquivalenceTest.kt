package org.jetbrains.bio.qfarm.evaluation.random

import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.SplittableRandom
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The faster random baseline (issue #29: plain window loop, one-pass Pareto filter, difference-array coverage,
 * counting AUC) gives the same windows, the same coverage counts and bit-identical AUCs as the former code, kept
 * below verbatim (oldBuildBestWindowsForShuffleDetailed, oldParetoFilterWindows, oldCoverageScoresFromWindows).
 */
class BaselineEquivalenceTest {

    private fun sizes(n: Int, steps: Int, r: SplittableRandom, kind: Int): List<Int> = when (kind) {
        0 -> (0..steps).map { 1 + ((n - 1).toDouble() * it / steps).toInt() }.distinct().sorted()      // like buildWindowSizes
        1 -> (1..n).toList()                                                                              // every size
        else -> List(steps) { 1 + r.nextInt(n + 5) }                                                       // unsorted, duplicates, k > n
    }

    @Test
    fun shufflesAreIdentical() {
        var cases = 0
        for (n in listOf(5, 50, 1000, 23_425)) for (rate in listOf(0.01, 0.05, 0.3, 0.5)) for (kind in 0..2) {
            if (kind == 1 && n > 1000) continue
            repeat(if (n > 1000) 3 else 8) { s ->
                val r = SplittableRandom(1000L * n + 31L * s + kind)
                val labels = IntArray(n) { if (r.nextDouble() < rate) 1 else 0 }
                labels[0] = 1; labels[n - 1] = 0
                val ws = sizes(n, 500, r, kind)
                val order = shuffledIndices(n, r)
                val shuffled = IntArray(n) { labels[order[it]] }

                val a = oldBuildBestWindowsForShuffleDetailed(shuffled, ws)
                val b = buildBestWindowsForShuffleDetailed(shuffled, ws)
                assertEquals(a.producedWindows, b.producedWindows, "windows n=$n rate=$rate kind=$kind")
                assertEquals(a.survivedWindows, b.survivedWindows, "Pareto survivors n=$n rate=$rate kind=$kind")

                val oldScores = oldCoverageScoresFromWindows(n, order, a.survivedWindows)
                val counts = coverageCountsFromWindows(n, order, b.survivedWindows)
                for (i in 0 until n) assertEquals(oldScores[i], counts[i].toDouble(), "coverage row $i")
                assertEquals(oldScores.toList(), coverageScoresFromWindows(n, order, b.survivedWindows).toList())

                val oldAuc = AUC.compute(labels, oldScores)
                val newAuc = countingAuc(labels, counts, counts.maxOrNull() ?: 0)
                assertEquals(oldAuc.toRawBits(), newAuc.toRawBits(), "AUC n=$n rate=$rate kind=$kind: $oldAuc vs $newAuc")
                cases++
            }
        }
        println("baseline: $cases shuffles identical")
    }

    @Test
    fun paretoFilterTiesAndDuplicates() {
        val r = SplittableRandom(7)
        repeat(2000) {
            // few distinct supports and positives, so equal supports and equal rates are frequent
            val w = List(1 + r.nextInt(40)) {
                val s = 1 + r.nextInt(8); WindowRule(r.nextInt(5), 0, s, r.nextInt(s + 1))
            }
            assertEquals(oldParetoFilterWindows(w), paretoFilterWindows(w))
        }
        println("Pareto filter: 2000 tie-heavy window sets identical")
    }
}

// ---------------- former implementation (HEAD before this change), verbatim ----------------

private fun oldBuildBestWindowsForShuffleDetailed(
    shuffledLabels: IntArray,
    windowSizes: List<Int>
): WindowBuildResult {
    val n = shuffledLabels.size
    val prefix = IntArray(n + 1)

    for (i in 0 until n) {
        prefix[i + 1] = prefix[i] + shuffledLabels[i]
    }

    val windows = mutableListOf<WindowRule>()

    for (k in windowSizes) {
        if (k !in 1..n) continue

        var bestStart = 0
        var bestPositiveSum = -1

        for (start in 0..(n - k)) {
            val positives = prefix[start + k] - prefix[start]

            if (positives > bestPositiveSum) {
                bestPositiveSum = positives
                bestStart = start
            }
        }

        windows += WindowRule(
            start = bestStart,
            endExclusive = bestStart + k,
            support = k,
            positives = bestPositiveSum
        )
    }

    val survived = oldParetoFilterWindows(windows)

    return WindowBuildResult(
        producedWindows = windows,
        survivedWindows = survived
    )
}

private fun oldParetoFilterWindows(
    windows: List<WindowRule>
): List<WindowRule> {
    return windows.filter { w ->
        windows.none { other ->
            other !== w &&
                    other.support >= w.support &&
                    other.positiveRate >= w.positiveRate &&
                    (
                            other.support > w.support ||
                                    other.positiveRate > w.positiveRate
                            )
        }
    }.sortedBy { it.support }
}

private fun oldCoverageScoresFromWindows(
    nRows: Int,
    order: IntArray,
    windows: List<WindowRule>
): DoubleArray {
    val counts = IntArray(nRows)

    for (w in windows) {
        for (pos in w.start until w.endExclusive) {
            val originalRowIndex = order[pos]
            counts[originalRowIndex]++
        }
    }

    return DoubleArray(nRows) { i ->
        counts[i].toDouble()
    }
}

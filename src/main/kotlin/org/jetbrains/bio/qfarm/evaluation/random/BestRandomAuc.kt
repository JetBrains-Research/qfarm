package org.jetbrains.bio.qfarm.evaluation.random

import org.jetbrains.bio.qfarm.datasetWithHeader
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.SplittableRandom
import java.util.random.RandomGenerator
import kotlin.math.min

data class WindowRule(
    val start: Int,
    val endExclusive: Int,
    val support: Int,
    val positives: Int
) {
    val positiveRate: Double
        get() = positives.toDouble() / support
}

data class AnalyticalShuffleResult(
    val auc: Double,
    val producedWindows: Int,
    val survivedWindows: Int,
    val maxScore: Double,
    val coveredRows: Int
)

fun generateAnalyticalRandomAucBaseline(
    nShuffles: Int = hp.randomAucBaselineColumns,
) {
    val start = System.nanoTime()

    println("Generating analytical random AUC baseline...")

    val labels = datasetWithHeader.labels
    val nRows = labels.size
    val positives = labels.count { it == 1 }

    val minSupport = hp.minSupport.coerceAtLeast(1)
    val maxSupport = min(
        hp.maxSupport,
        (hp.maxWidth * nRows + minSupport).toInt()
    ).coerceAtLeast(minSupport)

    val windowSizes = buildWindowSizes(
        minSupport = minSupport,
        maxSupport = maxSupport,
        nRows = nRows
    )

    println(
        "[Analytical baseline] nShuffles=$nShuffles | " +
                "nRows=$nRows | positives=$positives | " +
                "windowSizes=${windowSizes.size} | " +
                "support=$minSupport..$maxSupport | maxWidth=${hp.maxWidth}"
    )

    println(
        "[Analytical baseline] sampled k preview: " +
                windowSizes.take(8).joinToString(", ") +
                if (windowSizes.size > 8) " ... ${windowSizes.takeLast(3).joinToString(", ")}" else ""
    )

    val nThreads = Runtime.getRuntime().availableProcessors()
    val executor = Executors.newFixedThreadPool(nThreads)

    val tasks = (0 until nShuffles).map { idx ->
        Callable {

            val rng = SplittableRandom(
                seedForShuffle(
                    rootSeed = hp.seed,
                    shuffleIndex = idx
                )
            )

            val result = analyticalRandomAucOneShuffleDetailed(
                labels = labels,
                windowSizes = windowSizes,
                random = rng
            )

            if (
                idx == 0 ||
                (idx + 1) % 25 == 0 ||
                idx + 1 == nShuffles
            ) {
                println(
                    "[Analytical baseline] ${idx + 1}/$nShuffles | " +
                            "AUC=${"%.4f".format(result.auc)} | " +
                            "windows=${result.producedWindows}->${result.survivedWindows} | " +
                            "coveredRows=${result.coveredRows} | " +
                            "maxScore=${"%.0f".format(result.maxScore)}"
                )
            }

            result
        }
    }

    // always stop the pool: a failing shuffle must end the run, not leave live threads behind
    val results = try {
        executor.invokeAll(tasks).map { it.get() }
    } finally {
        executor.shutdownNow()
    }

    val aucs = results.map { it.auc }
    RandomAucBaseline.aucs = aucs

    val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
    val sorted = aucs.sorted()

    val avgSurvivors = results.map { it.survivedWindows }.average()
    val avgProduced = results.map { it.producedWindows }.average()
    val avgCoveredRows = results.map { it.coveredRows }.average()
    val avgMaxScore = results.map { it.maxScore }.average()

    println(
        "Analytical random AUC baseline ready | " +
                "n=${aucs.size} | " +
                "median=${"%.4f".format(sorted[sorted.size / 2])} | " +
                "p95=${"%.4f".format(percentile(sorted, 95.0))} | " +
                "max=${"%.4f".format(aucs.maxOrNull())} | " +
                "time=${"%.2f".format(elapsed)}s"
    )

    println(
        "[Analytical baseline summary] " +
                "avgWindows=${"%.1f".format(avgProduced)}->${"%.1f".format(avgSurvivors)} | " +
                "avgCoveredRows=${"%.1f".format(avgCoveredRows)} | " +
                "avgMaxScore=${"%.2f".format(avgMaxScore)}"
    )
}

fun analyticalRandomAucOneShuffleDetailed(
    labels: IntArray,
    windowSizes: List<Int>,
    random: RandomGenerator
): AnalyticalShuffleResult {

    val n = labels.size
    val order = shuffledIndices(
        n = n,
        random = random
    )

    val shuffledLabels = IntArray(n)
    for (i in 0 until n) {
        shuffledLabels[i] = labels[order[i]]
    }

    val windowBuild = buildBestWindowsForShuffleDetailed(
        shuffledLabels = shuffledLabels,
        windowSizes = windowSizes
    )

    // same score as the nodes (--roc-score); FITTED refits the weights on the shuffle's windows (same in-sample optimism)
    val ff = org.jetbrains.bio.qfarm.params.finalFrontParams
    val score = if (ff.level1Count) org.jetbrains.bio.qfarm.params.RocScore.COUNT else ff.score
    if (score == org.jetbrains.bio.qfarm.params.RocScore.COUNT) {
        // count score: small integers, so the AUC is computed by counting (same value as AUC.compute, see countingAuc)
        val counts = coverageCountsFromWindows(nRows = n, order = order, windows = windowBuild.survivedWindows)
        var maxCount = 0
        var covered = 0
        for (c in counts) { if (c > maxCount) maxCount = c; if (c > 0) covered++ }
        return AnalyticalShuffleResult(
            auc = countingAuc(labels, counts, maxCount),
            producedWindows = windowBuild.producedWindows.size,
            survivedWindows = windowBuild.survivedWindows.size,
            maxScore = maxCount.toDouble(),
            coveredRows = covered
        )
    }
    val scores = when (score) {
        org.jetbrains.bio.qfarm.params.RocScore.COUNT -> error("handled above")
        org.jetbrains.bio.qfarm.params.RocScore.GAIN ->
            gainScoresFromWindows(nRows = n, order = order, windows = windowBuild.survivedWindows, base = labels.sum().toDouble() / n)
        org.jetbrains.bio.qfarm.params.RocScore.FITTED -> {
            val sets = windowBuild.survivedWindows.map { w ->
                java.util.BitSet(n).also { b -> for (pos in w.start until w.endExclusive) b.set(order[pos]) }
            }
            org.jetbrains.bio.qfarm.evolution.selection.fittedScoresOfRowSets(sets, labels, ff.fitRidge)
        }
    }

    val auc = AUC.compute(labels, scores)

    return AnalyticalShuffleResult(
        auc = auc,
        producedWindows = windowBuild.producedWindows.size,
        survivedWindows = windowBuild.survivedWindows.size,
        maxScore = scores.maxOrNull() ?: 0.0,
        coveredRows = scores.count { it > 0.0 }
    )
}

data class WindowBuildResult(
    val producedWindows: List<WindowRule>,
    val survivedWindows: List<WindowRule>
)

fun shuffledIndices(
    n: Int,
    random: RandomGenerator
): IntArray {

    val arr = IntArray(n) { it }

    for (i in n - 1 downTo 1) {

        val j = random.nextInt(i + 1)

        val tmp = arr[i]
        arr[i] = arr[j]
        arr[j] = tmp
    }

    return arr
}

fun buildBestWindowsForShuffleDetailed(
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

        // plain while loop: same starts in the same order as `for (start in 0..(n - k))`, about 4x faster
        val lastStart = n - k
        var start = 0
        while (start <= lastStart) {
            val positives = prefix[start + k] - prefix[start]

            if (positives > bestPositiveSum) {
                bestPositiveSum = positives
                bestStart = start
            }
            start++
        }

        windows += WindowRule(
            start = bestStart,
            endExclusive = bestStart + k,
            support = k,
            positives = bestPositiveSum
        )
    }

    val survived = paretoFilterWindows(windows)

    return WindowBuildResult(
        producedWindows = windows,
        survivedWindows = survived
    )
}

/**
 * Windows not dominated by another window (support >= and positive rate >=, one of them strictly), sorted by support.
 *
 * One pass from the largest support down instead of comparing all pairs: a window is dominated exactly when a window
 * with larger support has a rate >= its own, or a window with the same support has a larger rate. Same survivors and
 * same order as the pairwise filter (kept order, then a stable sort by support).
 */
fun paretoFilterWindows(
    windows: List<WindowRule>
): List<WindowRule> {
    val n = windows.size
    val rate = DoubleArray(n) { windows[it].positiveRate }
    val bySupportDesc = (0 until n).sortedByDescending { windows[it].support }
    val keep = BooleanArray(n)
    var maxRateLarger = Double.NEGATIVE_INFINITY      // largest rate among windows with a larger support
    var g = 0
    while (g < n) {
        val support = windows[bySupportDesc[g]].support
        var h = g
        var groupMax = Double.NEGATIVE_INFINITY
        while (h < n && windows[bySupportDesc[h]].support == support) { groupMax = maxOf(groupMax, rate[bySupportDesc[h]]); h++ }
        for (q in g until h) {
            val i = bySupportDesc[q]
            keep[i] = rate[i] > maxRateLarger && !(rate[i] < groupMax)
        }
        maxRateLarger = maxOf(maxRateLarger, groupMax)
        g = h
    }
    return windows.filterIndexed { i, _ -> keep[i] }.sortedBy { it.support }
}

/** Number of windows covering each row: difference array over the shuffled positions, then one pass over the rows. */
fun coverageCountsFromWindows(
    nRows: Int,
    order: IntArray,
    windows: List<WindowRule>
): IntArray {
    val diff = IntArray(nRows + 1)
    for (w in windows) {
        diff[w.start]++
        diff[w.endExclusive]--
    }
    val counts = IntArray(nRows)
    var running = 0
    for (pos in 0 until nRows) {
        running += diff[pos]
        counts[order[pos]] = running
    }
    return counts
}

fun coverageScoresFromWindows(
    nRows: Int,
    order: IntArray,
    windows: List<WindowRule>
): DoubleArray {
    val counts = coverageCountsFromWindows(nRows, order, windows)
    return DoubleArray(nRows) { i -> counts[i].toDouble() }
}

/**
 * AUC of integer scores 0..maxCount by counting, the same value as `AUC.compute(labels, counts as doubles)`: every
 * score value gets the midrank of its group, (2·below + count + 1) / 2 as in Midrank, and the sum of the positives'
 * midranks is exact in both (multiples of 1/2 far below 2^52), so the final formula gives the same double.
 */
fun countingAuc(labels: IntArray, counts: IntArray, maxCount: Int): Double {
    val total = IntArray(maxCount + 1)
    val pos = IntArray(maxCount + 1)
    var m = 0
    for (i in counts.indices) {
        total[counts[i]]++
        if (labels[i] == 1) { pos[counts[i]]++; m++ }
    }
    val neg = counts.size - m
    require(m > 0 && neg > 0) { "AUC needs both classes: $m positives, $neg negatives" }
    var below = 0L
    var sumPositiveRanks = 0.0
    for (v in 0..maxCount) {
        if (total[v] == 0) continue
        val midRank = (2 * below + total[v] + 1) / 2.0
        sumPositiveRanks += pos[v] * midRank
        below += total[v]
    }
    val mPos = m.toDouble()
    val nNeg = neg.toDouble()
    return (sumPositiveRanks - mPos * (mPos + 1) / 2.0) / (mPos * nNeg)
}

/** Positive rate of the smallest covering window per row (base rate if none): the GAIN score of the windows. */
fun gainScoresFromWindows(nRows: Int, order: IntArray, windows: List<WindowRule>, base: Double): DoubleArray {
    val scores = DoubleArray(nRows) { base }
    val best = IntArray(nRows) { Int.MAX_VALUE }
    for (w in windows) {
        if (w.support == 0) continue
        for (pos in w.start until w.endExclusive) {
            val r = order[pos]
            if (w.support < best[r]) { best[r] = w.support; scores[r] = w.positiveRate }
        }
    }
    return scores
}

fun buildWindowSizes(
    minSupport: Int,
    maxSupport: Int,
    nRows: Int,
    steps: Int = hp.popSizeFull
): List<Int> {
    val lo = minSupport.coerceIn(1, nRows)
    val hi = maxSupport.coerceIn(lo, nRows)

    if (hi - lo <= steps) {
        return (lo..hi).toList()
    }

    val sizes = mutableSetOf<Int>()

    sizes += lo
    sizes += hi

    for (i in 0..steps) {
        val k = lo + ((hi - lo).toDouble() * i / steps).toInt()
        sizes += k.coerceIn(lo, hi)
    }

    return sizes.sorted()
}

fun percentile(
    sortedValues: List<Double>,
    p: Double
): Double {
    require(sortedValues.isNotEmpty()) {
        "Cannot compute percentile of empty list."
    }

    val clamped = p.coerceIn(0.0, 100.0)
    val pos = (sortedValues.size - 1) * (clamped / 100.0)
    val lo = kotlin.math.floor(pos).toInt()
    val hi = kotlin.math.ceil(pos).toInt()

    if (lo == hi) return sortedValues[lo]

    val weight = pos - lo
    return sortedValues[lo] * (1.0 - weight) + sortedValues[hi] * weight
}

private fun seedForShuffle(
    rootSeed: Long,
    shuffleIndex: Int
): Long {

    return rootSeed +
            shuffleIndex.toLong() *
            -7046029254386353131L
}

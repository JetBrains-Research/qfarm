package org.jetbrains.bio.qfarm.statistics.delong

import org.apache.commons.math3.distribution.NormalDistribution
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The primitive midrank sort and the single ranking in DeLong (issue #29) give bit-identical ranks, AUCs and DeLong
 * results to the former implementation, kept below verbatim as the reference (OldMidrank, OldAuc, OldDeLong).
 */
class MidrankEquivalenceTest {

    private fun same(a: Double, b: Double, what: String) =
        assertEquals(a.toRawBits(), b.toRawBits(), "$what: old $a, new $b")

    /** Score vectors of the kinds QFARM produces: rule counts (many ties), fitted sums, signed zeros, constants. */
    private fun scores(r: Random, n: Int, kind: Int): DoubleArray = when (kind) {
        0 -> DoubleArray(n) { r.nextInt(6).toDouble() }                          // count score, heavy ties
        1 -> DoubleArray(n) { r.nextInt(200).toDouble() }                        // count score, many rules
        2 -> DoubleArray(n) { if (r.nextDouble() < 0.3) 0.0 else r.nextDouble() * 5 }   // fitted, zeros
        3 -> DoubleArray(n) { (r.nextInt(7) - 3) * 0.25 }                         // few values incl. negatives
        4 -> DoubleArray(n) { if (r.nextBoolean()) 0.0 else -0.0 }                // signed zeros only
        5 -> DoubleArray(n) { 1.0 }                                               // all tied
        6 -> DoubleArray(n) { it.toDouble() }                                     // already sorted
        7 -> DoubleArray(n) { (n - it).toDouble() }                               // reverse sorted
        else -> DoubleArray(n) { r.nextDouble() * 2 - 1 }                             // continuous
    }

    private fun labels(r: Random, n: Int): IntArray {
        val l = IntArray(n) { if (r.nextDouble() < 0.25) 1 else 0 }
        l[0] = 1; l[1] = 1; l[n - 1] = 0; l[n - 2] = 0                           // at least 2 of each class
        return l
    }

    @Test
    fun ranksAreBitIdentical() {
        val r = Random(29)
        var cases = 0
        for (n in listOf(1, 2, 3, 5, 10, 100, 1000, 23_425)) for (kind in 0..8) repeat(if (n > 1000) 2 else 10) {
            val v = scores(r, n, kind)
            val a = OldMidrank.compute(v); val b = Midrank.compute(v)
            for (i in v.indices) same(a[i], b[i], "rank n=$n kind=$kind i=$i")
            cases++
        }
        // arrays with NaN take the former path
        val v = doubleArrayOf(1.0, Double.NaN, 0.0, Double.NaN, 1.0, -0.0)
        val a = OldMidrank.compute(v); val b = Midrank.compute(v)
        for (i in v.indices) same(a[i], b[i], "rank with NaN i=$i")
        println("ranks: $cases vectors identical")
    }

    @Test
    fun aucAndDeLongAreBitIdentical() {
        val r = Random(30)
        var cases = 0
        for (n in listOf(4, 10, 100, 1000, 5000, 23_425)) for (k1 in 0..8) for (k2 in listOf(0, 2, 8)) {
            val y = labels(r, n)
            val s1 = scores(r, n, k1); val s2 = if (k2 == k1) s1.copyOf() else scores(r, n, k2)
            same(OldAuc.compute(y, s1), AUC.compute(y, s1), "AUC n=$n kind=$k1")
            val o = OldDeLong.compare(y, s1, s2); val x = DeLongCalculator.compare(y, s1, s2)
            val tag = "DeLong n=$n kinds=$k1/$k2"
            same(o.auc1, x.auc1, "$tag auc1"); same(o.auc2, x.auc2, "$tag auc2")
            same(o.variance1, x.variance1, "$tag var1"); same(o.variance2, x.variance2, "$tag var2")
            same(o.covariance, x.covariance, "$tag cov"); same(o.zScore, x.zScore, "$tag z")
            same(o.pOneSided, x.pOneSided, "$tag p1"); same(o.pTwoSided, x.pTwoSided, "$tag p2")
            cases++
        }
        println("AUC and DeLong: $cases cases identical")
    }
}

// ---------------- former implementation (HEAD before this change), verbatim ----------------

private object OldMidrank {

    /**
     * Computes midranks for an array.
     * Ties receive the average of their rank positions.
     */
    fun compute(values: DoubleArray): DoubleArray {

        val n = values.size
        val indices = values.indices.sortedBy { values[it] }

        val ranks = DoubleArray(n)

        var i = 0
        while (i < n) {

            var j = i
            while (j + 1 < n &&
                values[indices[j]] == values[indices[j + 1]]
            ) {
                j++
            }

            // Midrank for tied group
            val midRank = (i + j + 2) / 2.0  // +1 for 1-based ranks

            for (k in i..j) {
                ranks[indices[k]] = midRank
            }

            i = j + 1
        }

        return ranks
    }
}
private object OldAuc {

    /**
     * Fast AUC computation using rank identity.
     */
    fun compute(
        labels: IntArray,
        scores: DoubleArray
    ): Double {

        require(labels.size == scores.size)

        val n = scores.size

        val ranks = OldMidrank.compute(scores)

        var sumPositiveRanks = 0.0
        var m = 0
        var neg = 0

        for (i in 0 until n) {
            if (labels[i] == 1) {
                sumPositiveRanks += ranks[i]
                m++
            } else {
                neg++
            }
        }

        require(m > 0 && neg > 0) { "AUC needs both classes: $m positives, $neg negatives" }

        val nNeg = neg.toDouble()
        val mPos = m.toDouble()

        return (sumPositiveRanks - mPos * (mPos + 1) / 2.0) / (mPos * nNeg)
    }
}
private object OldDeLong {

    fun compare(
        labels: IntArray,
        scores1: DoubleArray,
        scores2: DoubleArray
    ): DeLongResult {

        require(labels.size == scores1.size) { "labels and scores1 must have same length" }
        require(labels.size == scores2.size) { "labels and scores2 must have same length" }

        require(labels.any { it == 1 } && labels.any { it == 0 }) {
            "Both positive and negative labels required"
        }

        require(scores1.none { it.isNaN() }) { "scores1 contains NaN" }
        require(scores2.none { it.isNaN() }) { "scores2 contains NaN" }
        require(labels.all { it == 0 || it == 1 }) {
            "Labels must be binary (0 or 1)"
        }

        val positives = labels.count { it == 1 }
        val negatives = labels.count { it == 0 }

        require(positives >= 2) {
            "At least 2 positive samples required for DeLong test"
        }

        require(negatives >= 2) {
            "At least 2 negative samples required for DeLong test"
        }

        // --- Step 1: Split positives and negatives once ---
        val positives1 = ArrayList<Double>()
        val negatives1 = ArrayList<Double>()

        val positives2 = ArrayList<Double>()
        val negatives2 = ArrayList<Double>()

        for (i in labels.indices) {
            if (labels[i] == 1) {
                positives1.add(scores1[i])
                positives2.add(scores2[i])
            } else {
                negatives1.add(scores1[i])
                negatives2.add(scores2[i])
            }
        }

        require(positives1.isNotEmpty() && negatives1.isNotEmpty()) {
            "Need at least one positive and one negative sample"
        }

        val m = positives1.size
        val n = negatives1.size

        // --- Step 2: Compute AUCs using existing utility ---
        val auc1 = OldAuc.compute(labels, scores1)
        val auc2 = OldAuc.compute(labels, scores2)

        // --- Step 3: Compute contributions ---
        val (v10_1, v01_1) = computeContributionsFast(labels, scores1)
        val (v10_2, v01_2) = computeContributionsFast(labels, scores2)

        // --- Step 4: Compute variances ---
        val var1 =
            variance(v10_1) / m +
                    variance(v01_1) / n

        val var2 =
            variance(v10_2) / m +
                    variance(v01_2) / n

        // --- Step 5: Compute covariance ---
        val cov =
            covariance(v10_1, v10_2) / m +
                    covariance(v01_1, v01_2) / n

        // --- Step 6: Compute z-score ---
        // the variance of the difference is >= 0 in theory; rounding could make it slightly negative (sqrt -> NaN),
        // which only happens when both scores rank the rows (almost) identically: treat it like 0 (no evidence)
        val varianceDiff = var1 + var2 - 2 * cov
        val noVariance = !(varianceDiff > 0.0)
        val denominator = if (noVariance) 0.0 else sqrt(varianceDiff)

        val deltaAuc = auc2 - auc1

        val zEffect = if (noVariance) {
            0.0
        } else {
            deltaAuc / denominator
        }

        val normal = NormalDistribution()

        val pTwoSided = if (noVariance) {
            1.0
        } else {
            // TODO: see both one-sided ..., 2min(.,.)
            2 * normal.cumulativeProbability(-abs(zEffect))
        }

        // One-sided: H1: AUC2 > AUC1
        val pOneSided = if (noVariance) {
            1.0
        } else {
            normal.cumulativeProbability(-zEffect)
        }

        return DeLongResult(
            auc1 = auc1,
            auc2 = auc2,
            variance1 = var1,
            variance2 = var2,
            covariance = cov,
            zScore = zEffect,
            pTwoSided = pTwoSided,
            pOneSided = pOneSided
        )
    }

    private fun computeContributionsFast(
        labels: IntArray,
        scores: DoubleArray
    ): Pair<DoubleArray, DoubleArray> {

        val n = scores.size

        val ranksAll = OldMidrank.compute(scores)

        val positiveScores = ArrayList<Double>()
        val negativeScores = ArrayList<Double>()

        val positiveIndices = ArrayList<Int>()
        val negativeIndices = ArrayList<Int>()

        for (i in 0 until n) {
            if (labels[i] == 1) {
                positiveScores.add(scores[i])
                positiveIndices.add(i)
            } else {
                negativeScores.add(scores[i])
                negativeIndices.add(i)
            }
        }

        val m = positiveScores.size
        val nNeg = negativeScores.size

        val ranksPos = OldMidrank.compute(positiveScores.toDoubleArray())
        val ranksNeg = OldMidrank.compute(negativeScores.toDoubleArray())

        val v10 = DoubleArray(m)
        val v01 = DoubleArray(nNeg)

        // V10
        for (i in 0 until m) {
            val globalRank = ranksAll[positiveIndices[i]]
            val localRank = ranksPos[i]
            v10[i] = (globalRank - localRank) / nNeg
        }

        // V01
        for (j in 0 until nNeg) {
            val globalRank = ranksAll[negativeIndices[j]]
            val localRank = ranksNeg[j]
            v01[j] = 1.0 - (globalRank - localRank) / m
        }

        return Pair(v10, v01)
    }

    private fun variance(values: DoubleArray): Double {
        val mean = values.average()
        var sum = 0.0
        for (v in values) {
            sum += (v - mean) * (v - mean)
        }
        return sum / (values.size - 1) // sample variance
    }

    private fun covariance(a: DoubleArray, b: DoubleArray): Double {
        require(a.size == b.size)

        val meanA = a.average()
        val meanB = b.average()

        var sum = 0.0
        for (i in a.indices) {
            sum += (a[i] - meanA) * (b[i] - meanB)
        }

        return sum / (a.size - 1) // sample covariance
    }


}
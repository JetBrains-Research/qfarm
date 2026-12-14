package org.jetbrains.bio.qfarm.statistics.delong

internal object AUC {

    /**
     * Fast AUC computation using rank identity.
     */
    fun compute(
        labels: IntArray,
        scores: DoubleArray
    ): Double {

        require(labels.size == scores.size)

        return fromRanks(labels, Midrank.compute(scores))
    }

    /** AUC from midranks already computed for the scores (same arithmetic as [compute]). */
    fun fromRanks(
        labels: IntArray,
        ranks: DoubleArray
    ): Double {

        val n = ranks.size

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
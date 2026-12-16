package org.jetbrains.bio.qfarm.statistics.delong

internal object Midrank {

    /**
     * Computes midranks for an array.
     * Ties receive the average of their rank positions.
     *
     * Sorts the row indices with a primitive quicksort instead of a boxed sort. The ranks are the same as before: the
     * sorted sequence of values is the same (same `Double.compare` order) and does not depend on how ties are ordered,
     * tie groups are formed with `==` on that sequence as before, and every row gets the midrank of its group. Arrays
     * with NaN keep the former boxed sort (there each NaN is its own group, in index order); scores never contain NaN.
     */
    fun compute(values: DoubleArray): DoubleArray {
        if (values.any { it.isNaN() }) return computeByIndexSort(values)

        val n = values.size
        val idx = IntArray(n) { it }
        sortIndices(idx, values, 0, n - 1)        // same value order as the boxed Double comparison (-0.0 before 0.0)

        val ranks = DoubleArray(n)
        var i = 0
        while (i < n) {
            var j = i
            while (j + 1 < n && values[idx[j]] == values[idx[j + 1]]) j++
            val midRank = (i + j + 2) / 2.0       // +1 for 1-based ranks
            for (k in i..j) ranks[idx[k]] = midRank
            i = j + 1
        }
        return ranks
    }

    /** Sorts [idx] (positions lo..hi) by `values[idx]` in `Double.compare` order: quicksort, insertion sort below 24. */
    private fun sortIndices(idx: IntArray, values: DoubleArray, lo0: Int, hi0: Int) {
        var lo = lo0
        var hi = hi0
        while (hi - lo > 24) {
            // median of three as pivot
            val mid = (lo + hi) ushr 1
            if (cmp(values, idx[mid], idx[lo]) < 0) swap(idx, mid, lo)
            if (cmp(values, idx[hi], idx[lo]) < 0) swap(idx, hi, lo)
            if (cmp(values, idx[hi], idx[mid]) < 0) swap(idx, hi, mid)
            val pivot = values[idx[mid]]
            // three-way partition: < pivot | == pivot | > pivot (many ties in count scores)
            var lt = lo
            var gt = hi
            var k = lo
            while (k <= gt) {
                val c = java.lang.Double.compare(values[idx[k]], pivot)
                if (c < 0) swap(idx, lt++, k++) else if (c > 0) swap(idx, k, gt--) else k++
            }
            // recurse into the smaller part, loop on the larger one
            if (lt - lo < hi - gt) { sortIndices(idx, values, lo, lt - 1); lo = gt + 1 }
            else { sortIndices(idx, values, gt + 1, hi); hi = lt - 1 }
        }
        for (a in lo + 1..hi) {
            val x = idx[a]
            var b = a - 1
            while (b >= lo && cmp(values, idx[b], x) > 0) { idx[b + 1] = idx[b]; b-- }
            idx[b + 1] = x
        }
    }

    private fun cmp(values: DoubleArray, a: Int, b: Int) = java.lang.Double.compare(values[a], values[b])
    private fun swap(idx: IntArray, a: Int, b: Int) { val t = idx[a]; idx[a] = idx[b]; idx[b] = t }

    /** The former implementation (boxed index sort); used only for arrays with NaN. */
    private fun computeByIndexSort(values: DoubleArray): DoubleArray {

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

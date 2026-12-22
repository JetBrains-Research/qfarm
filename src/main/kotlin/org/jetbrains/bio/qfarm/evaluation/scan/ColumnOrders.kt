package org.jetbrains.bio.qfarm.evaluation.scan

import java.util.concurrent.ConcurrentHashMap

/**
 * Rows of one column in ascending value order, with the runs of equal values ("groups").
 *
 * `order[p]` is the row at sorted position p, `rank[row]` its position. `groupStart[p]` and `groupEnd[p]` are the first
 * position and the exclusive last position of the run of equal values that position p belongs to. A window of
 * positions that starts at a group start and ends at a group end is exactly the set of rows whose value lies in a
 * closed interval, i.e. a QFARM rule condition.
 */
class ColumnOrder(
    val order: IntArray,
    val rank: IntArray,
    val groupStart: IntArray,
    val groupEnd: IntArray,
    /** Number of distinct values. */
    val groups: Int
)

/** Per-column orders of a dataset, computed on first use and cached. Values must be finite, as for the kd tree. */
class ColumnOrders(private val data: List<DoubleArray>) {

    private val cache = ConcurrentHashMap<Int, ColumnOrder>()

    fun of(column: Int): ColumnOrder = cache.computeIfAbsent(column) { build(it) }

    /** Value of the row at sorted position [pos] of [column]. */
    fun valueAt(column: Int, pos: Int): Double = data[of(column).order[pos]][column]

    private fun build(column: Int): ColumnOrder {
        val n = data.size
        val values = DoubleArray(n) { row ->
            val v = data[row][column]
            require(v.isFinite()) { "Row $row, attribute $column contains NaN or Infinity: $v" }
            v
        }
        val order = (0 until n).sortedWith { a, b ->
            val c = values[a].compareTo(values[b])
            if (c != 0) c else a.compareTo(b)
        }.toIntArray()
        val rank = IntArray(n)
        for (p in 0 until n) rank[order[p]] = p

        val groupStart = IntArray(n)
        val groupEnd = IntArray(n)
        var groups = 0
        var p = 0
        while (p < n) {
            var q = p + 1
            while (q < n && values[order[q]] == values[order[p]]) q++
            for (i in p until q) { groupStart[i] = p; groupEnd[i] = q }
            groups++
            p = q
        }
        return ColumnOrder(order, rank, groupStart, groupEnd, groups)
    }
}

package org.jetbrains.bio.qfarm.util

import java.util.stream.IntStream

fun computeSortedColumns(dataset: List<DoubleArray>): List<DoubleArray> {
    require(dataset.isNotEmpty()) { "dataset is empty" }

    val rows = dataset.size
    val cols = dataset[0].size

    // Validate rectangular dataset
    if (dataset.any { it.size != cols }) {
        throw IllegalArgumentException("Inconsistent row lengths in dataset")
    }

    // Collect the non-NaN values per column into plain arrays (sorted below; -0.0 sorts before 0.0, as before)
    val columns = Array(cols) { DoubleArray(rows) }
    val counts = IntArray(cols)
    for (r in 0 until rows) {
        val row = dataset[r]
        for (c in 0 until cols) {
            val v = row[c]
            if (!v.isNaN()) columns[c][counts[c]++] = v
        }
    }
    for (c in 0 until cols) require(counts[c] > 0) { "Column $c contains only NaN values" }

    // Sort each column independently
    val sortedColumns = ArrayList<DoubleArray>(cols)
    for (c in 0 until cols) sortedColumns.add(if (counts[c] == rows) columns[c] else columns[c].copyOf(counts[c]))
    if (cols > 10 && rows > 10_000) {
        // Parallel sort for large problems
        IntStream.range(0, cols).parallel().forEach { c -> sortedColumns[c].sort() }
    } else {
        sortedColumns.forEach { it.sort() }
    }

    return sortedColumns
}

fun cumulativePercentage(sortedValues: DoubleArray, threshold: Double): Double {
    require(sortedValues.isNotEmpty()) { "Empty array" }

    // Since the array is sorted ascending, we can stop early using binary search
    val idx = sortedValues.binarySearch(threshold)

    // binarySearch returns:
    //  - exact index if found (>= 0)
    //  - negative insertion point (-insertionIndex - 1) if not found
    val count = if (idx >= 0) {
        // move forward to include duplicates equal to threshold
        var i = idx + 1
        while (i < sortedValues.size && sortedValues[i] <= threshold) i++
        i
    } else {
        val insertionPoint = -idx - 1
        insertionPoint
    }

    return (count.toDouble() / sortedValues.size) * 100.0
}

fun computeBoundsFromSorted(sortedColumns: List<DoubleArray>): Array<DoubleArray> {
    require(sortedColumns.isNotEmpty()) { "No columns to process" }

    val out = Array(sortedColumns.size) { DoubleArray(2) }
    for (i in sortedColumns.indices) {
        val col = sortedColumns[i]
        require(col.isNotEmpty()) { "Encountered empty column at index $i" }
        out[i][0] = col[0]                    // min
        out[i][1] = col[col.lastIndex]        // max
    }

    return out
}

package org.jetbrains.bio.qfarm.util

import com.univocity.parsers.csv.*
import org.jetbrains.bio.qfarm.params.BLUE
import org.jetbrains.bio.qfarm.params.RESET
import java.io.*
import java.util.zip.GZIPInputStream


// ---------------------------------------------------------------------
// Data model
// ---------------------------------------------------------------------
data class DatasetWithHeader(
    val header: List<String>,
    // TODO: see if changing to column-wise data is faster
    //  also see if Array<DoubleArray> can be faster
    val data: List<DoubleArray>,
    var labels: IntArray,
    /** Columns of the file that were not loaded: name -> reason (excluded, non-numeric with an example, no values). */
    val ignoredColumns: Map<String, String> = emptyMap()
)

/** How many ignored columns are listed one by one (console, check); the rest are counted. */
internal const val IGNORED_COLUMNS_LISTED = 20

/** "name (reason)" lines of [ignored], at most [IGNORED_COLUMNS_LISTED], plus a count of the rest. */
fun describeIgnoredColumns(ignored: Map<String, String>): List<String> =
    ignored.entries.take(IGNORED_COLUMNS_LISTED).map { (n, why) -> "$n ($why)" } +
            if (ignored.size > IGNORED_COLUMNS_LISTED) listOf("... and ${ignored.size - IGNORED_COLUMNS_LISTED} more") else emptyList()

fun delimiterFor(filePath: String): Char =
    when {
        filePath.endsWith(".tsv") || filePath.endsWith(".tsv.gz") -> '\t'
        filePath.endsWith(".csv") || filePath.endsWith(".csv.gz") -> ','
        else -> error("Unknown dataset format: $filePath")
    }


// ---------------------------------------------------------------------
// Dataset loader
// ---------------------------------------------------------------------
fun loadNumericDataset(
    filePath: String,
    excludeColumns: Set<String> = emptySet()
): DatasetWithHeader {

    // -----------------------------------------------------------------
    // Reader (supports .gz)
    // -----------------------------------------------------------------
    val reader: Reader =
        if (filePath.endsWith(".gz")) {
            BufferedReader(InputStreamReader(GZIPInputStream(FileInputStream(filePath))))
        } else {
            BufferedReader(FileReader(filePath))
        }

    // -----------------------------------------------------------------
    // UniVocity parser configuration (wide tables)
    // -----------------------------------------------------------------
    val settings = CsvParserSettings().apply {
        format.delimiter = delimiterFor(filePath)
        isLineSeparatorDetectionEnabled = true
        maxColumns = 50_000
        maxCharsPerColumn = 1_000_000
        nullValue = ""
        emptyValue = ""
    }

    val parser = CsvParser(settings)

    // -----------------------------------------------------------------
    // Stream the rows: each cell is parsed once, straight into a number row (NaN for an empty cell). A column stops
    // being parsed at its first non-numeric cell (it is dropped), so no cell is kept as text.
    // -----------------------------------------------------------------
    parser.beginParsing(reader)
    val header = parser.parseNext()?.toList()
    require(header != null) { "Dataset is empty" }
    val cols = header.size
    val excluded = BooleanArray(cols) { header[it] in excludeColumns }
    val invalid = BooleanArray(cols)            // a non-numeric cell was seen
    val firstText = arrayOfNulls<String>(cols)
    val firstTextRow = IntArray(cols)
    val nonNa = IntArray(cols)                  // finite values
    val parsedRows = ArrayList<DoubleArray>()
    while (true) {
        val cells = parser.parseNext() ?: break
        val r = parsedRows.size
        val row = DoubleArray(cols)
        for (c in 0 until cols) {
            if (excluded[c] || invalid[c]) { row[c] = Double.NaN; continue }
            val cell = cells.getOrNull(c)
            val v = cell?.toDoubleOrNull()
            if (v == null) {
                row[c] = Double.NaN
                if (!cell.isNullOrBlank()) {
                    invalid[c] = true
                    firstText[c] = cell.trim()
                    firstTextRow[c] = r + 1
                }
            } else {
                row[c] = v
                if (v.isFinite()) nonNa[c]++
            }
        }
        parsedRows += row
    }
    parser.stopParsing()

    println("${BLUE}=== Dataset parsing ===$RESET")
    println("Columns present ($cols)")

    // -----------------------------------------------------------------
    // Column-wise validation
    // -----------------------------------------------------------------
    val keptIndices = mutableListOf<Int>()
    val keptNames = mutableListOf<String>()
    val ignoredColumns = linkedMapOf<String, String>()
    val nonNaCounts = mutableMapOf<String, Int>()

    for (c in 0 until cols) {
        val name = header[c]
        when {
            excluded[c] -> ignoredColumns[name] = "explicitly excluded"
            invalid[c] ->
                // the whole column is dropped on its first non-numeric cell (e.g. NA, null, text)
                ignoredColumns[name] = "non-numeric value '${firstText[c]!!.take(30)}' in data row ${firstTextRow[c]}"
            nonNa[c] == 0 -> ignoredColumns[name] = "no numeric values"
            else -> {
                keptIndices.add(c)
                keptNames.add(name)
                nonNaCounts[name] = nonNa[c]
            }
        }
    }

    // -----------------------------------------------------------------
    // Logging
    // -----------------------------------------------------------------
    // always reported (a column with one NA or text cell is dropped entirely)
    println("\nIgnored columns (${ignoredColumns.size}):")
    if (ignoredColumns.isEmpty()) println("  (none)")
    else describeIgnoredColumns(ignoredColumns).forEach { println("  - $it") }

    if (keptNames.size < 100) {
        println("\nNumeric columns kept:")
        keptNames.forEach {
            println("  - $it (non-NA values: ${nonNaCounts[it]})")
        }
    }

    require(keptIndices.isNotEmpty()) {
        "No numeric columns left after filtering."
    }

    // -----------------------------------------------------------------
    // Build GA-friendly matrix (the parsed rows are reused when every column is kept)
    // -----------------------------------------------------------------
    val data: List<DoubleArray> =
        if (keptIndices.size == cols) parsedRows
        else {
            val kept = keptIndices.toIntArray()
            for (r in parsedRows.indices) {
                val full = parsedRows[r]
                parsedRows[r] = DoubleArray(kept.size) { j -> full[kept[j]] }
            }
            parsedRows
        }

    println("\nFinal dataset shape: rows=${data.size}, cols=${keptIndices.size}")

    return DatasetWithHeader(
        header = keptNames,
        data = data,
        labels = intArrayOf(),  // add after preprocessing RHS
        ignoredColumns = ignoredColumns
    )
}

/**
 * Predictor columns (every column but [rhsIndex]) holding NaN (empty cell) or ±Infinity, over the rows whose RHS is
 * not NaN (rows with a missing RHS are dropped anyway): column index -> 1-based data row numbers (1 = first row after
 * the header). The fitness index cannot handle such values, so search / validate stop on them.
 */
fun nonFinitePredictorCells(dataset: DatasetWithHeader, rhsIndex: Int): Map<Int, List<Int>> {
    val out = sortedMapOf<Int, MutableList<Int>>()
    for ((r, row) in dataset.data.withIndex()) {
        if (row[rhsIndex].isNaN()) continue
        for (c in row.indices) if (c != rhsIndex && !row[c].isFinite()) out.getOrPut(c) { mutableListOf() } += r + 1
    }
    return out
}

fun removeRowsWithNaNRHS(
    dataset: DatasetWithHeader,
    rhsIndex: Int
): DatasetWithHeader {

    val filteredData = dataset.data.filter { row ->
        !row[rhsIndex].isNaN()
    }

    println("Removed ${dataset.data.size - filteredData.size} rows with RHS = NaN")

    return dataset.copy(data = filteredData)
}

fun computeLabelsFast(
    dataset: List<DoubleArray>,
    rhsIndex: Int,
    lower: Double,
    upper: Double
): IntArray {

    val labels = IntArray(dataset.size)

    for (i in dataset.indices) {
        val v = dataset[i][rhsIndex]
        labels[i] = if (v >= lower && v <= upper) 1 else 0
    }

    return labels
}

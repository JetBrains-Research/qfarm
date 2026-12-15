package org.jetbrains.bio.qfarm.util

import com.univocity.parsers.csv.*
import org.jetbrains.bio.qfarm.params.BLUE
import org.jetbrains.bio.qfarm.params.RESET
import java.io.*
import java.nio.file.Files
import java.util.stream.IntStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The streaming loader and the primitive percentile sort (issue #87) give the same columns, values (bit for bit),
 * ignored columns with reasons, console output and errors as the former implementation, kept below verbatim
 * (oldLoadNumericDataset, oldComputeSortedColumns).
 */
class DatasetLoaderEquivalenceTest {

    private class Outcome(val header: List<String>?, val data: List<LongArray>?, val ignored: List<Pair<String, String>>?,
                          val sorted: List<LongArray>?, val sortError: String?, val error: String?, val out: String)

    private fun run(load: () -> DatasetWithHeader, sort: (List<DoubleArray>) -> List<DoubleArray>): Outcome {
        val buf = ByteArrayOutputStream(); val prev = System.out
        System.setOut(PrintStream(buf, true, "UTF-8"))
        try {
            val d = try { load() } catch (e: Exception) {
                return Outcome(null, null, null, null, null, "${e::class.simpleName}: ${e.message}", buf.toString("UTF-8"))
            }
            var sorted: List<LongArray>? = null; var sortError: String? = null
            try { sorted = sort(d.data).map { col -> LongArray(col.size) { col[it].toRawBits() } } }
            catch (e: Exception) { sortError = "${e::class.simpleName}: ${e.message}" }
            return Outcome(d.header, d.data.map { row -> LongArray(row.size) { row[it].toRawBits() } },
                d.ignoredColumns.entries.map { it.key to it.value }, sorted, sortError, null, buf.toString("UTF-8"))
        } finally { System.setOut(prev) }
    }

    private fun check(file: File, excl: Set<String>, what: String) {
        val a = run({ oldLoadNumericDataset(file.path, excl) }, ::oldComputeSortedColumns)
        val b = run({ loadNumericDataset(file.path, excl) }, ::computeSortedColumns)
        assertEquals(a.error, b.error, "$what: error")
        assertEquals(a.out, b.out, "$what: console output")
        assertEquals(a.header, b.header, "$what: header")
        assertEquals(a.ignored, b.ignored, "$what: ignored columns")
        assertEquals(a.data?.size, b.data?.size, "$what: rows")
        a.data?.indices?.forEach { assertEquals(a.data[it].toList(), b.data!![it].toList(), "$what: row $it") }
        assertEquals(a.sortError, b.sortError, "$what: sort error")
        assertEquals(a.sorted?.size, b.sorted?.size, "$what: sorted columns")
        a.sorted?.indices?.forEach { assertEquals(a.sorted[it].toList(), b.sorted!![it].toList(), "$what: sorted column $it") }
    }

    private val dir: File = Files.createTempDirectory("loader-eq").toFile().apply { deleteOnExit() }
    private var fileNo = 0
    private fun write(text: String, ext: String): File {
        val f = File(dir, "f${fileNo++}.$ext")
        if (ext.endsWith(".gz")) GZIPOutputStream(FileOutputStream(f)).use { it.write(text.toByteArray()) } else f.writeText(text)
        return f
    }

    @Test
    fun `hand-made files give identical results`() {
        val cases = listOf(
            "a,b,y\n1,2,0\n3,4,1\n" to emptySet<String>(),
            "a,b,y\n1,NA,0\n3,4,1\n" to emptySet(),                      // NA drops b
            "a,b,y\n1,,0\n,4,1\n5,6,1\n" to emptySet(),                  // empty cells
            "a,b,y\n1,inf,0\n-Infinity,4,1\nNaN,6,1\n" to emptySet(),     // non-finite values
            "a,b,y\n-0,0,0\n0,-0.0,1\n-0.0,1e-300,1\n" to emptySet(),     // signed zeros
            "a,b,y\n 1 ,\" 2\",0\n3, ,1\n" to emptySet(),                // spaces, quoted cells
            "a,b,y\n1,2\n3,4,1,9,9\n" to emptySet(),                       // short and long rows
            "a,a,y\n1,x,0\n2,3,1\n" to emptySet(),                         // duplicate names
            ",b,y\n1,2,0\n2,3,1\n" to emptySet(),                          // empty name
            "id,sex,a,y\nr1,F,1,0\nr2,M,2,1\n" to emptySet(),               // text columns
            "id,a,y\nr1,1,0\nr2,2,1\n" to setOf("id", "a"),                // excluded columns
            "a,b,y\r\n1,2,0\r\n3,4,1\r\n" to emptySet(),               // Windows line ends
            "a,b,y\n,,\n,,\n" to emptySet(),                               // no numeric values at all
            "a,b,y\n" to emptySet(),                                         // header only
            "" to emptySet(),                                                 // empty file
            "a,b,y\n1,2,0\n\n3,4,1\n" to emptySet(),                     // empty line
            "x\n1\nnull\n3\n" to emptySet(),                              // the only column dropped
            "a,y\n1e5,0\n.5,1\n5.,0\n0x10,1\n" to emptySet(),            // number formats
        )
        for ((k, case) in cases.withIndex()) for (ext in listOf("csv", "csv.gz", "tsv")) {
            val text = if (ext == "tsv") case.first.replace(',', '\t') else case.first
            check(write(text, ext), case.second, "case $k ($ext)")
        }
    }

    @Test
    fun `random files give identical results`() {
        val r = Random(87)
        val cells = listOf("", " ", "NA", "null", "inf", "-inf", "NaN", "abc", "-0", "0", "1e3", " 7 ", "\"1,5\"", "+2", "1_0")
        repeat(400) { k ->
            val cols = 1 + r.nextInt(12); val rows = r.nextInt(60)
            val header = List(cols) { c -> if (r.nextInt(15) == 0) "c${r.nextInt(cols)}" else "c$c" }
            val textRate = listOf(0.0, 0.002, 0.02, 0.2)[r.nextInt(4)]
            val sb = StringBuilder(header.joinToString(",")).append('\n')
            repeat(rows) {
                val n = when (r.nextInt(20)) { 0 -> cols - 1; 1 -> cols + 1; else -> cols }.coerceAtLeast(1)
                sb.append(List(n) {
                    when {
                        r.nextDouble() < textRate -> cells[r.nextInt(cells.size)]
                        r.nextInt(3) == 0 -> r.nextInt(-5, 6).toString()
                        else -> (r.nextDouble() * 100 - 50).toString()
                    }
                }.joinToString(",")).append('\n')
            }
            val excl = header.filter { r.nextInt(8) == 0 }.toSet()
            val ext = listOf("csv", "csv.gz")[r.nextInt(2)]
            check(write(sb.toString(), ext), excl, "random file $k")
        }
    }

    @Test
    fun `percentile sort is identical on large columns (parallel branch)`() {
        val r = Random(29)
        val data = List(12_000) { DoubleArray(12) { c -> if (r.nextInt(10) == 0) Double.NaN else if (c % 3 == 0) r.nextInt(-3, 4).toDouble() * (if (r.nextBoolean()) 1.0 else -0.0 + 1.0) else r.nextDouble() } }
        val a = oldComputeSortedColumns(data); val b = computeSortedColumns(data)
        for (c in a.indices) assertEquals(a[c].map { it.toRawBits() }, b[c].map { it.toRawBits() }, "column $c")
    }
}

// ---------------------------------------------------------------------------- former implementation, verbatim

private fun oldLoadNumericDataset(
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
    // Parse all rows
    // -----------------------------------------------------------------
    val rows = parser.parseAll(reader)
    require(rows.isNotEmpty()) { "Dataset is empty" }

    val header = rows.first().toList()
    val rawData = rows.drop(1)

    val cols = header.size
    val rowsCount = rawData.size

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

        if (name in excludeColumns) {
            ignoredColumns[name] = "explicitly excluded"
            continue
        }

        var nonNa = 0
        var valid = true
        var firstText: String? = null
        var firstTextRow = 0

        for (r in 0 until rowsCount) {
            val cell = rawData[r].getOrNull(c)

            val v = cell?.toDoubleOrNull()
            if (v == null) {
                if (!cell.isNullOrBlank()) {
                    valid = false
                    firstText = cell.trim()
                    firstTextRow = r + 1
                    break
                }
            } else if (v.isFinite()) {
                nonNa++
            }
        }

        if (valid && nonNa > 0) {
            keptIndices.add(c)
            keptNames.add(name)
            nonNaCounts[name] = nonNa
        } else if (valid && nonNa == 0) {
            ignoredColumns[name] = "no numeric values"
        } else {
            // the whole column is dropped on its first non-numeric cell (e.g. NA, null, text)
            ignoredColumns[name] = "non-numeric value '${firstText!!.take(30)}' in data row $firstTextRow"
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
    // Build GA-friendly matrix
    // -----------------------------------------------------------------
    val data = List(rowsCount) { r ->
        DoubleArray(keptIndices.size) { j ->
            val cell = rawData[r].getOrNull(keptIndices[j])
            cell?.toDoubleOrNull() ?: Double.NaN
        }
    }

    println("\nFinal dataset shape: rows=${data.size}, cols=${keptIndices.size}")

    return DatasetWithHeader(
        header = keptNames,
        data = data,
        labels = intArrayOf(),  // add after preprocessing RHS
        ignoredColumns = ignoredColumns
    )
}


private fun oldComputeSortedColumns(dataset: List<DoubleArray>): List<DoubleArray> {
    require(dataset.isNotEmpty()) { "dataset is empty" }

    val rows = dataset.size
    val cols = dataset[0].size

    // Validate rectangular dataset
    if (dataset.any { it.size != cols }) {
        throw IllegalArgumentException("Inconsistent row lengths in dataset")
    }

    // Collect finite values per column
    val columns = Array(cols) { ArrayList<Double>(rows) }

    for (r in 0 until rows) {
        val row = dataset[r]
        for (c in 0 until cols) {
            val v = row[c]
            if (!v.isNaN()) {
                columns[c].add(v)
            }
        }
    }

    // Sort each column independently
    val sortedColumns = ArrayList<DoubleArray>(cols)

    if (cols > 10 && rows > 10_000) {
        // Parallel sort for large problems
        IntStream.range(0, cols).parallel().forEach { c ->
            val col = columns[c]
            col.sort()
        }
        for (c in 0 until cols) {
            require(columns[c].isNotEmpty()) {
                "Column $c contains only NaN values"
            }
            sortedColumns.add(columns[c].toDoubleArray())
        }
    } else {
        for (c in 0 until cols) {
            val col = columns[c]
            require(col.isNotEmpty()) {
                "Column $c contains only NaN values"
            }
            col.sort()
            sortedColumns.add(col.toDoubleArray())
        }
    }

    return sortedColumns
}


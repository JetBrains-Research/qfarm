package org.jetbrains.bio.qfarm

import com.github.ajalt.clikt.core.CliktError
import io.jenetics.util.RandomRegistry
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.logger.InitialRuntimeEstimator
import org.jetbrains.bio.qfarm.logger.ProgressLogger
import org.jetbrains.bio.qfarm.logger.ValidationProgressLogger
import org.jetbrains.bio.qfarm.output.OutputManager
import org.jetbrains.bio.qfarm.output.logs.RuleTreeJsonWriter
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeLabelsFast
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.cumulativePercentage
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.util.DiscreteColumnInfo
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import org.jetbrains.bio.qfarm.util.loadNumericDataset
import org.jetbrains.bio.qfarm.util.removeRowsWithNaNRHS

// all these become lateinit / vars, initialized by initEnvironment()
lateinit var OUTPUT: OutputManager
lateinit var PROGRESS: ProgressLogger
lateinit var VALIDATION_PROGRESS: ValidationProgressLogger
lateinit var GLOBAL_ENV: EvolutionEnvironment
lateinit var datasetWithHeader: DatasetWithHeader
lateinit var columnNames: List<String>
lateinit var sortedColumns: List<DoubleArray>
lateinit var bounds: Array<DoubleArray>
lateinit var percentileProvider: SortedColumnsPercentileProvider
lateinit var init_cfg: RuleInitConfig
lateinit var discreteInfo: DiscreteColumnInfo
lateinit var rightGene: AttributeGene
var rightAttrIndex: Int = -1

var TOPRULES: MutableList<List<Int>> = mutableListOf()
lateinit var RULE_JSON_WRITER: RuleTreeJsonWriter


fun initEnvironment(
    dataPath: String,
    rhsName: String,
    rhsRange: Pair<Double?, Double?>? = null,          // nullable endpoints
    rhsPercentiles: Pair<Double, Double>? = null,      // 0.0–1.0
    /** How the RHS range is named in the error when it selects every row or none (validate: the original run's). */
    rhsOrigin: String = "The RHS range"
) {
    println("initEnvironment called with:")
    println("  dataset = $dataPath")
    println("  rhsName = $rhsName")
    println("  rhsRange = $rhsRange")
    println("  rhsPercentiles = $rhsPercentiles")

    datasetWithHeader = loadNumericDataset(
        filePath = dataPath,
        excludeColumns = hp.excludedColumns.toSet()
    )

    columnNames = datasetWithHeader.header
    rightAttrIndex = columnNames.indexOf(rhsName)
    if (rightAttrIndex < 0) {
        val why = datasetWithHeader.ignoredColumns[rhsName]
        throw CliktError(
            if (why != null) "Right-hand-side column '$rhsName' of $dataPath was not loaded: $why. " +
                    "QFARM drops a column with any non-numeric cell (e.g. NA); clean that column or its rows."
            else "Right-hand-side column '$rhsName' not found in $dataPath."
        )
    }

    // missing / infinite predictor values: stop here with the column names (the fitness index would fail later)
    val nonFinite = org.jetbrains.bio.qfarm.util.nonFinitePredictorCells(datasetWithHeader, rightAttrIndex)
    if (nonFinite.isNotEmpty()) {
        val cols = nonFinite.keys.map { columnNames[it] }
        val details = nonFinite.entries.take(10).joinToString("\n") { (c, rows) ->
            "  ${columnNames[c]}: ${rows.size} empty or non-finite cell(s), data rows ${rows.take(5).joinToString(", ")}" +
                    if (rows.size > 5) ", ..." else ""
        } + if (nonFinite.size > 10) "\n  ... and ${nonFinite.size - 10} more column(s)" else ""
        throw CliktError(
            "${cols.size} predictor column(s) of $dataPath have empty or non-finite values " +
                    "(data row 1 = first row after the header):\n$details\n" +
                    "QFARM does not support missing predictor values: drop those rows, or exclude the columns with " +
                    "--excl-cols ${cols.joinToString(",")}"
        )
    }

    datasetWithHeader = removeRowsWithNaNRHS(datasetWithHeader, rightAttrIndex)

    sortedColumns = computeSortedColumns(datasetWithHeader.data)
    discreteInfo = detectDiscreteColumns(
        sortedColumns = sortedColumns,
        maxDistinct = org.jetbrains.bio.qfarm.params.DISCRETE_MAX_DISTINCT
    )
    bounds = computeBoundsFromSorted(sortedColumns)
    percentileProvider = SortedColumnsPercentileProvider(sortedColumns)

    val minC = bounds[rightAttrIndex][0]
    val maxC = bounds[rightAttrIndex][1]

    // TODO: what the actual fuck... remove the double translation from percentile to percentile
    val (rhsLo, rhsHi) = when {
        rhsRange != null -> {
            val (loOpt, hiOpt) = rhsRange
            val lo = loOpt ?: minC   // null → MIN
            val hi = hiOpt ?: maxC   // null → MAX
            require(lo <= hi) { "--rhs-range lower must be <= upper" }
            lo to hi
        }
        rhsPercentiles != null -> {
            val (pLo, pHi) = rhsPercentiles
            val lo = percentileProvider.value(rightAttrIndex, pLo)
            val hi = percentileProvider.value(rightAttrIndex, pHi)
            require(lo <= hi) { "--rhs-range-percentile lower must be <= upper" }
            lo to hi
        }
        // search requires one of the two options and validate always passes rhsRange
        else -> error("initEnvironment needs rhsRange or rhsPercentiles")
    }

    println("RANGE: $rhsLo to $rhsHi")
    val rhsPercLo = cumulativePercentage(sortedColumns[rightAttrIndex], rhsLo)
    val rhsPercHi = cumulativePercentage(sortedColumns[rightAttrIndex], rhsHi)
    hp.lowRight = rhsPercLo
    hp.upRight = rhsPercHi

    init_cfg = RuleInitConfig(
        rightAttrIndex = rightAttrIndex,
        bounds = bounds,
        percentile = percentileProvider
    )

    // display only (summaries print "[lo%, hi%]"): unlike the rule genes, pLeft / pRight are on 0-100 here
    rightGene = AttributeGene(
        attributeIndex = rightAttrIndex,
        lowerBound = rhsLo,
        upperBound = rhsHi,
        min = minC,
        max = maxC,
        pLeft = rhsPercLo,
        pRight = rhsPercHi,
        cfg = init_cfg
    )

    datasetWithHeader.labels = computeLabelsFast(
        dataset = datasetWithHeader.data,
        rhsIndex = rightAttrIndex,
        lower = rhsLo,
        upper = rhsHi
    )

    val positives = datasetWithHeader.labels.sum()
    val nRows = datasetWithHeader.labels.size
    println("Positive labels: $positives / $nRows")

    // AUC (random baseline, DeLong) needs both classes: stop here with a plain message instead of failing later
    if (positives == 0 || positives == nRows) {
        val range = "$rhsName ∈ [$rhsLo, $rhsHi]"
        throw CliktError(
            if (positives == 0) "$rhsOrigin $range selects no rows of $dataPath (0 positives): AUC is undefined. Choose a range that contains some rows."
            else "$rhsOrigin $range covers all $nRows rows of $dataPath (0 negatives): AUC is undefined. Choose a narrower range."
        )
    }

    GLOBAL_ENV = EvolutionEnvironment(
        datasetWithHeader = datasetWithHeader,
        columnNames = columnNames,
        sortedColumns = sortedColumns,
        bounds = bounds,
        percentileProvider = percentileProvider,
        discreteInfo = discreteInfo,
        rightAttrIndex = rightAttrIndex
    )

    val discreteNames = columnNames.indices
        .filter { discreteInfo.isDiscrete[it] }
        .map { columnNames[it] to discreteInfo.values[it]!!.contentToString() }

    println("Discrete columns detected:")
    discreteNames.forEach { (name, values) ->
        println("  - $name: $values")
    }

}

/** The search progress logger (search only; validate has its own [ValidationProgressLogger]). */
fun initSearchProgress() {
    val searchableAttributes =
        columnNames.indices.count {
            it != rightAttrIndex
        }

    val datasetRows =
        datasetWithHeader.labels.size

    PROGRESS = ProgressLogger(
        maxDepth =
            hp.maxDepth,

        maxFirstChildren =
            hp.maxFirstChildren,

        maxChildren =
            hp.maxChildren,

        randomBaselineColumns =
            hp.randomAucBaselineColumns,

        availableThreads =
            Runtime.getRuntime()
                .availableProcessors(),

        searchableAttributes =
            searchableAttributes,

        initialCheapEvolutionSeconds =
            InitialRuntimeEstimator
                .cheapEvolutionSeconds(
                    datasetRows =
                        datasetRows,
                    population =
                        hp.popSizeCheap,
                    generations =
                        hp.maxGenCheap
                ),

        initialFullEvolutionSeconds =
            InitialRuntimeEstimator
                .fullEvolutionSeconds(
                    datasetRows =
                        datasetRows,
                    population =
                        hp.popSizeFull,
                    generations =
                        hp.maxGenFull
                ),

        initialRandomAucSeconds =
            InitialRuntimeEstimator
                .randomAucSeconds(
                    datasetRows =
                        datasetRows,
                    randomAucColumns =
                        hp.randomAucBaselineColumns
                ),

        initialFinalizationSeconds =
            1.0
    )
}

fun initializeRandomGenerator() {
    RandomRegistry.random(
        java.util.Random(hp.seed)
    )

    println("Random seed: ${hp.seed}")
}

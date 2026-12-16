package org.jetbrains.bio.qfarm

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.params.BLUE
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.util.check.CheckIssue
import org.jetbrains.bio.qfarm.util.check.errors
import org.jetbrains.bio.qfarm.util.check.formatCheckNumber
import org.jetbrains.bio.qfarm.util.check.printCheckResult
import org.jetbrains.bio.qfarm.util.check.printColumnQuantiles
import org.jetbrains.bio.qfarm.util.check.resolveCheckRhsRange
import org.jetbrains.bio.qfarm.util.check.warnings
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeLabelsFast
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import org.jetbrains.bio.qfarm.util.loadNumericDataset
import org.jetbrains.bio.qfarm.util.removeRowsWithNaNRHS

class CheckCommand : CliktCommand(name = "check") {

    override fun commandHelp(context: Context): String = """
        Check whether a dataset can be used by QFARM.

        The dataset is parsed and inspected without running rule search,
        evolution, random-AUC generation, or validation.

        Column quantiles and detected discrete columns are reported.

        The RHS is optional. When supplied, RHS-specific checks are also
        performed. An RHS range may optionally be supplied using either an
        absolute range or percentile range.
    """.trimIndent()

    override fun commandHelpEpilog(context: Context): String = """
        Examples:

          Check only the dataset:
            java -jar qfarm.jar check \
              --data data.csv

          Check the dataset and an RHS column:
            java -jar qfarm.jar check \
              --data data.csv \
              --rhs y

          Check an RHS percentile range:
            java -jar qfarm.jar check \
              --data data.csv \
              --rhs y \
              --rhs-range-percentile 80,100

          Check an absolute RHS range:
            java -jar qfarm.jar check \
              --data data.csv \
              --rhs y \
              --rhs-range 4.0,MAX
    """.trimIndent()

    private val dataPath by option(
        "--data",
        metavar = "PATH",
        help = "Path to the CSV or TSV dataset."
    ).required()

    private val rhsName by option(
        "--rhs",
        metavar = "COLUMN",
        help = "Optional right-hand-side target column."
    )

    private val rhsRangeArg by option(
        "--rhs-range",
        metavar = "LOW,HIGH",
        help = """
            Optional absolute RHS range. Accepts LOW,HIGH or LOW..HIGH.
            MIN and MAX may be used for open endpoints.
        """.trimIndent()
    )

    private val rhsPctArg by option(
        "--rhs-range-percentile",
        metavar = "LOW,HIGH",
        help = """
            Optional percentile RHS range, with values between 0 and 100.
            Accepts LOW,HIGH or LOW..HIGH.
        """.trimIndent()
    )

    private val exclColsOpt by option(
        "--excl-cols",
        metavar = "COL1,COL2,...",
        help = "Optional comma-separated columns to exclude."
    )

    override fun run() {

        val issues = mutableListOf<CheckIssue>()

        // -------------------------------------------------------------
        // CLI consistency
        // -------------------------------------------------------------

        if (rhsRangeArg != null && rhsPctArg != null) {
            printCheckResult(
                errors = listOf(
                    "Only one of --rhs-range and --rhs-range-percentile may be specified."
                ),
                warnings = emptyList()
            )
            throw ProgramResult(1)
        }

        if (rhsName == null && (rhsRangeArg != null || rhsPctArg != null)) {
            printCheckResult(
                errors = listOf(
                    "--rhs must be specified when an RHS range is provided."
                ),
                warnings = emptyList()
            )
            throw ProgramResult(1)
        }

        val excludedColumns =
            exclColsOpt
                ?.split(',')
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toSet()
                ?: emptySet()

        // -------------------------------------------------------------
        // Dataset loading
        // -------------------------------------------------------------

        var dataset = try {
            loadNumericDataset(
                filePath = dataPath,
                excludeColumns = excludedColumns
            )
        } catch (e: Exception) {
            printCheckResult(
                errors = listOf(
                    e.message ?: "Dataset could not be loaded."
                ),
                warnings = emptyList()
            )
            throw ProgramResult(1)
        }

        // -------------------------------------------------------------
        // Optional RHS
        //
        // Match initEnvironment behaviour: if RHS is given, rows with
        // NaN RHS are removed BEFORE sorted columns are calculated.
        // -------------------------------------------------------------

        val rhsIndex: Int? =
            if (rhsName != null) {
                val index = dataset.header.indexOf(rhsName)

                if (index < 0) {
                    val why = dataset.ignoredColumns[rhsName]
                    printCheckResult(
                        errors = listOf(
                            if (why != null) "Right-hand-side column '$rhsName' was not loaded: $why " +
                                    "(a column with any non-numeric cell, e.g. NA, is dropped)."
                            else "Right-hand-side column '$rhsName' was not found among the numeric columns."
                        ),
                        warnings = emptyList()
                    )
                    throw ProgramResult(1)
                }

                dataset = removeRowsWithNaNRHS(
                    dataset = dataset,
                    rhsIndex = index
                )

                index
            } else {
                null
            }

        // -------------------------------------------------------------
        // Columns that were not loaded (dropped on any non-numeric cell, e.g. NA or text)
        // -------------------------------------------------------------

        val dropped = dataset.ignoredColumns.filterValues { it != "explicitly excluded" }
        if (dropped.isNotEmpty()) {
            issues += CheckIssue.Warning(
                "${dropped.size} column(s) are not used (a column with any non-numeric cell, e.g. NA, is dropped): " +
                        org.jetbrains.bio.qfarm.util.describeIgnoredColumns(dropped).joinToString("; ")
            )
        }

        // -------------------------------------------------------------
        // Non-finite value checks
        // -------------------------------------------------------------

        for (columnIndex in dataset.header.indices) {
            val name = dataset.header[columnIndex]

            val infiniteCount =
                dataset.data.count { row ->
                    val value = row[columnIndex]
                    !value.isNaN() && !value.isFinite()
                }

            if (infiniteCount > 0) {
                issues += CheckIssue.Error(
                    "$name contains $infiniteCount non-finite value(s) " +
                            "(Infinity or -Infinity)."
                )
            }
        }

        // -------------------------------------------------------------
        // Same structures used by initEnvironment
        // -------------------------------------------------------------

        val sortedColumns = try {
            computeSortedColumns(dataset.data)
        } catch (e: Exception) {
            printCheckResult(
                errors =
                    issues.errors() +
                            (e.message ?: "Could not compute sorted columns."),
                warnings =
                    issues.warnings()
            )
            throw ProgramResult(1)
        }

        val bounds =
            computeBoundsFromSorted(sortedColumns)

        val percentileProvider =
            SortedColumnsPercentileProvider(sortedColumns)

        val discreteInfo =
            detectDiscreteColumns(
                sortedColumns = sortedColumns,
                maxDistinct = org.jetbrains.bio.qfarm.params.DISCRETE_MAX_DISTINCT
            )

        // -------------------------------------------------------------
        // General dataset checks
        // -------------------------------------------------------------

        for (columnIndex in dataset.header.indices) {

            val name =
                dataset.header[columnIndex]

            val totalRows =
                dataset.data.size

            val availableValues =
                sortedColumns[columnIndex].size

            val missing =
                totalRows - availableValues

            if (missing > 0) {
                val percentage =
                    if (totalRows == 0) {
                        0.0
                    } else {
                        missing.toDouble() / totalRows * 100.0
                    }

                // search / validate stop on missing values in a predictor column (the fitness index needs them)
                if (rhsIndex != null && columnIndex != rhsIndex) {
                    issues += CheckIssue.Error(
                        "$name contains $missing missing value(s) " +
                                "(${formatCheckNumber(percentage)}%): search stops on missing predictor values; " +
                                "drop those rows or use --excl-cols $name."
                    )
                } else {
                    issues += CheckIssue.Warning(
                        "$name contains $missing missing value(s) " +
                                "(${formatCheckNumber(percentage)}%)."
                    )
                }
            }

            val min =
                bounds[columnIndex][0]

            val max =
                bounds[columnIndex][1]

            if (min == max) {
                issues += CheckIssue.Warning(
                    "$name is constant: all usable values are ${formatCheckNumber(min)}."
                )
            }

            // an identifier used as a predictor can give false rules (#42); the target itself is not checked
            if (columnIndex != rhsIndex) {
                idLikeReasons(name, dataset.data.map { it[columnIndex] }, sortedColumns[columnIndex])?.let { why ->
                    val arg = if (name.any { it.isWhitespace() }) "\"$name\"" else name
                    issues += CheckIssue.Warning(
                        "$name looks like an identifier ($why). An ID can give false rules; " +
                                "if it is one, exclude it with --excl-cols $arg."
                    )
                }
            }
        }

        // -------------------------------------------------------------
        // Quantiles
        // -------------------------------------------------------------

        printColumnQuantiles(
            dataset = dataset,
            percentileProvider = percentileProvider
        )

        // -------------------------------------------------------------
        // Optional RHS details
        // -------------------------------------------------------------

        if (rhsIndex != null) {

            println()
            println("${BLUE}=== RHS check ===$RESET")
            println("RHS: ${dataset.header[rhsIndex]}")

            val minRhs =
                bounds[rhsIndex][0]

            val maxRhs =
                bounds[rhsIndex][1]

            println(
                "Bounds: ${formatCheckNumber(minRhs)} to " +
                        formatCheckNumber(maxRhs)
            )

            // a bad --rhs-range / --rhs-range-percentile value is a check error (exit 1), not a stack trace
            fun rangeError(e: RuntimeException): Pair<Double, Double>? {
                val option = if (rhsRangeArg != null) "--rhs-range" else "--rhs-range-percentile"
                issues += CheckIssue.Error("Invalid $option: ${e.message ?: "invalid value"}")
                return null
            }

            val resolvedRange =
                try {
                    resolveCheckRhsRange(
                        rhsRangeArg = rhsRangeArg,
                        rhsPctArg = rhsPctArg,
                        rhsIndex = rhsIndex,
                        min = minRhs,
                        max = maxRhs,
                        percentileProvider = percentileProvider
                    )
                } catch (e: IllegalArgumentException) {
                    rangeError(e)
                } catch (e: IllegalStateException) {
                    rangeError(e)
                }

            if (resolvedRange != null) {

                val (lower, upper) =
                    resolvedRange

                if (lower > upper) {
                    issues += CheckIssue.Error(
                        "RHS lower bound must not exceed the upper bound."
                    )
                } else {

                    println(
                        "RANGE: ${formatCheckNumber(lower)} to ${formatCheckNumber(upper)}"
                    )

                    val labels =
                        computeLabelsFast(
                            dataset = dataset.data,
                            rhsIndex = rhsIndex,
                            lower = lower,
                            upper = upper
                        )

                    val positives =
                        labels.sum()

                    println(
                        "Positive labels: $positives / ${labels.size}"
                    )

                    // search and validate stop on these (AUC needs both classes)
                    if (positives == 0) {
                        issues += CheckIssue.Error(
                            "The selected RHS range contains no positive rows (AUC is undefined)."
                        )
                    } else if (positives == labels.size) {
                        issues += CheckIssue.Error(
                            "The selected RHS range contains every row (no negatives, AUC is undefined)."
                        )
                    } else {
                        // few rows in one class: the tests have little power (#49). The count matters, not the share:
                        // 5% positives of 23,000 rows is plenty, 20% of 50 rows is not.
                        val negatives = labels.size - positives
                        val (small, cls) = if (positives <= negatives) positives to "positive" else negatives to "negative"
                        if (small < FEW_CLASS_ROWS) {
                            issues += CheckIssue.Warning(
                                "Only $small $cls row(s) (${formatCheckNumber(100.0 * small / labels.size)}% of " +
                                        "${labels.size}). With fewer than $FEW_CLASS_ROWS rows in a class the tests have " +
                                        "little power: real attributes can be missed, so a small or empty tree does not " +
                                        "mean there is no signal. Use more rows, or an RHS range that puts more rows in that class."
                            )
                        }
                    }
                }
            } else {
                println(
                    "No RHS range supplied; RHS column validity only was checked."
                )
            }
        }

        // -------------------------------------------------------------
        // Discrete columns
        // -------------------------------------------------------------

        println()
        println("${BLUE}=== Discrete columns ===$RESET")

        val discreteNames =
            dataset.header.indices
                .filter {
                    discreteInfo.isDiscrete[it]
                }

        if (discreteNames.isEmpty()) {
            println("  (none)")
        } else {
            discreteNames.forEach { index ->

                val values =
                    discreteInfo.values[index]
                        ?.joinToString(
                            prefix = "[",
                            postfix = "]"
                        ) {
                            formatCheckNumber(it)
                        }

                println(
                    "  - ${dataset.header[index]}: $values"
                )
            }
        }

        // -------------------------------------------------------------
        // Final status
        // -------------------------------------------------------------

        printCheckResult(
            errors = issues.errors(),
            warnings = issues.warnings()
        )

        if (issues.any { it is CheckIssue.Error }) {
            throw ProgramResult(1)
        }
    }
}


/**
 * Why a column looks like a row identifier (#42), or null. A column counts as one when its name looks like an ID
 * (id, *_id, *ID), or when its values are whole numbers, all different, in at least 20 rows (a continuous measurement
 * is also all different, hence the whole-number condition). Increasing or decreasing in row order is reported as
 * extra evidence. [values] are in row order, [sorted] the same values sorted.
 */
internal fun idLikeReasons(name: String, values: List<Double>, sorted: DoubleArray): String? {
    val present = values.filter { !it.isNaN() }
    // id, sample_id, Sample_ID, patientID; not "valid" or "Idade" (the capital ID suffix is case-sensitive)
    val nameLike = name.equals("id", ignoreCase = true) || name.endsWith("_id", ignoreCase = true) || name.endsWith("ID")
    val whole = present.isNotEmpty() && present.all { it.isFinite() && it == Math.rint(it) }
    val unique = sorted.size == present.size && (1 until sorted.size).all { sorted[it] != sorted[it - 1] }
    val valueLike = whole && unique && present.size >= 20
    if (!nameLike && !valueLike) return null
    val why = mutableListOf<String>()
    if (nameLike) why += "its name"
    if (valueLike) why += "whole numbers, a different one in every row"
    if (present.size >= 2) {
        val up = (1 until present.size).all { present[it] > present[it - 1] }
        val down = (1 until present.size).all { present[it] < present[it - 1] }
        if (up) why += "increasing in row order" else if (down) why += "decreasing in row order"
    }
    return why.joinToString(", ")
}

/**
 * check warns when the smaller class has fewer rows than this (#49). With 20 positives a single attribute needs an AUC
 * of about 0.68 to be found at alpha 0.05 with 80% power (Hanley & McNeil), and more after QFARM fits its intervals
 * and corrects for the number of attributes.
 */
internal const val FEW_CLASS_ROWS = 20

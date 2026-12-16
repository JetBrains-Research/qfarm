package org.jetbrains.bio.qfarm

import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.core.CliktError
import org.jetbrains.bio.qfarm.params.outputParams
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.parameters.options.*
import com.github.ajalt.clikt.parameters.types.double
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.long
import com.github.ajalt.clikt.parameters.types.choice
import org.jetbrains.bio.qfarm.params.RhsSpec
import org.jetbrains.bio.qfarm.params.rhsSpec
import org.jetbrains.bio.qfarm.util.parseAbsoluteRange
import org.jetbrains.bio.qfarm.util.parsePercentileRange
import kotlin.math.max
import kotlin.math.roundToInt
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.util.validate.loadRulesJson

class ValidateCommand : CliktCommand(name = "validate") {

    override fun commandHelp(context: Context): String = """
        Validate a previously generated QFARM rule tree on a dataset.

        Rule metadata and the original run hyperparameters are restored from
        the supplied JSONL log. Validation-specific options may override
        selected values.

        The Spearman threshold is stored in the JSONL log but deliberately
        not restored: if it is not given with --spearman-threshold, the
        current default is used.
    """.trimIndent()

    override fun commandHelpEpilog(context: Context): String = """
        Example:

          java -jar qfarm.jar validate \
            --data data.csv \
            --rules results/previous_run/log.jsonl \
            --seed 42 \
            --min-support 5 \
            --max-support 500 \
            --spearman-threshold 0.20

        The validation results are written to the run-specific results
        directory, including validation_summary.txt and the generated
        rule-tree outputs.
    """.trimIndent()

    private val dataPath by option(
        "--data",
        metavar = "PATH",
        help = "Path to the CSV dataset on which the rules will be validated."
    ).required()

    private val rulesPath by option(
        "--rules",
        metavar = "PATH",
        help = """
            Path to the QFARM JSONL log containing the previously generated
            rules and run metadata, normally results/<run-name>/log.jsonl.
        """.trimIndent()
    ).required()

    private val seedOpt by option(
        "--seed",
        metavar = "LONG",
        help = """
        Seed controlling all random number generation.
        Default: the seed of the original run (stored in the JSONL log).
    """.trimIndent()
    ).long()

    private val rhsFrom by option(
        "--rhs-from",
        metavar = "search|recompute",
        help = """
            How the RHS target range is set on the validation data.
            search: apply the search's absolute bounds as they are, e.g.
            [30, 40] (with --rhs-range 30,MAX, MAX is the search data's
            largest target value, so larger targets here are negatives).
            recompute: apply the search's request again on this data:
            --rhs-range-percentile 80,100 takes the top 20% of this data,
            MIN / MAX stand for this data's extremes, and plain numbers stay
            as they are. Needs a log written by a QFARM that records the
            request. Default: search.
        """.trimIndent()
    ).choice("search", "recompute").default("search")

    private val supportFrom by option(
        "--support-from",
        metavar = "search|scale",
        help = """
            How --min-support / --max-support are set on the validation data.
            search: the search's row counts as they are. scale: the search's
            counts times (rows here / rows in the search), rounded, so they
            stay the same share of the data; a maximum of at least the
            search's row count means "no limit" and is kept. --min-support /
            --max-support given here are used as they are. Needs a log that
            records the search's row count. Default: search.
        """.trimIndent()
    ).choice("search", "scale").default("search")

    private val minSupportOpt by option(
        "--min-support",
        metavar = "COUNT",
        help = """
            Override the minimum rule support stored in the JSONL metadata.
            When omitted, the stored value is used.
        """.trimIndent()
    ).int()

    private val maxSupportOpt by option(
        "--max-support",
        metavar = "COUNT",
        help = """
            Override the maximum rule support stored in the JSONL metadata.
            When omitted, the stored value is used.
        """.trimIndent()
    ).int()

    private val spearmanThresholdOpt by option(
        "--spearman-threshold",
        metavar = "VALUE",
        help = """
            Smoothed Spearman-distance threshold used during the final
            comparison with rules from the previous run. A rule at or above
            this threshold gets the status DIST_FAIL in the validation
            summary (and its children PARENT_FAIL); no rule is removed from
            the results. The value stored in the JSONL log is not used.
            Default: ${hp.spearmanThreshold}.
        """.trimIndent()
    ).double()

    private val outOpt by option(
        "--out",
        metavar = "DIR",
        help = """
            Folder in which the run folder is created: <dir>/validation_<search run name>_<timestamp>/.
            Created if it does not exist. Default: results (in the current
            folder).
        """.trimIndent()
    )

    private val svgMaxNodesOpt by option(
        "--svg-max-nodes",
        metavar = "COUNT",
        help = """
            Draw full_tree.dot / full_tree.svg only for trees with at most COUNT
            nodes (Graphviz is very slow on large trees, and the picture cannot
            be read anyway). 0 = never, -1 = always. All other outputs are
            written for any size. Default: ${outputParams.svgMaxNodes}.
        """.trimIndent()
    ).int()

    private val skipFailedChildren by option(
        "--skip-failed-children",
        help = """
            Do not re-evolve rules whose parent (or an earlier ancestor) failed:
            they would get PARENT_FAIL anyway. Saves their evolution time (often
            about half of validate). Skipped rules have no AUC, distance or plots
            and are not in the tree outputs; they are listed at the end of
            validation_summary.txt and in the tree.jsonl summary
            (skipped_parent_fail). Default: off (every rule is re-evolved).
        """.trimIndent()
    ).flag()

    override fun run() {
        echo("Running validation")
        echo("Dataset: $dataPath")
        echo("Rules: $rulesPath")

        // a missing or unreadable log is a clear error (no stack trace)
        val loaded = try {
            loadRulesJson(rulesPath)
        } catch (e: IllegalArgumentException) {
            throw CliktError("Cannot read $rulesPath: ${e.message}")
        }
        if (loaded.rules.isEmpty()) {
            // a search that found no rules is a normal result: nothing to validate, exit 0, no output folder
            echo("The search found no rules (${rulesPath} has no rule rows); nothing to validate.")
            return
        }
        val metadata = loaded.metadata

        val rhsName = metadata.rhs.rhs

        // RHS range on this data (#39, #89): the search's absolute bounds, or its request applied again
        var rhsRange: Pair<Double?, Double?>? = metadata.rhs.low to metadata.rhs.high
        var rhsPercentiles: Pair<Double, Double>? = null
        var rhsOrigin = "The original run's RHS range (absolute values)"
        rhsSpec = null
        if (rhsFrom == "recompute") {
            val given = metadata.rhs.given ?: throw CliktError(
                "--rhs-from recompute needs to know how the search's RHS range was given, but $rulesPath does not " +
                        "record it (written by an older QFARM). Use --rhs-from search (the default) or rerun the search."
            )
            try {
                if (given.isPercentile) {
                    val (pLo, pHi) = parsePercentileRange(given.value)
                    rhsPercentiles = (pLo / 100.0) to (pHi / 100.0)
                    rhsRange = null
                } else {
                    rhsRange = parseAbsoluteRange(given.value)   // MIN / MAX -> this data's extremes
                }
            } catch (e: IllegalArgumentException) {
                throw CliktError("Cannot apply the search's ${given.option} ${given.value}: ${e.message}")
            } catch (e: IllegalStateException) {
                throw CliktError("Cannot apply the search's ${given.option} ${given.value}: ${e.message}")
            }
            rhsSpec = given
            rhsOrigin = "The search's ${given.option} ${given.value}, applied to this data,"
            echo("RHS: the search's ${given.option} ${given.value}, applied to this data (--rhs-from recompute)")
        }

        val hpFromJson = metadata.hyperparameters

        // The Spearman threshold of the original run is stored (hyperparameters.spearmanThreshold) but deliberately
        // not restored: keep the current default unless --spearman-threshold is given.
        val defaultSpearmanThreshold = hp.spearmanThreshold

        hp = hpFromJson.copy(
            dataPath = dataPath,
            rightAttribute = rhsName,
            seed = seedOpt ?: hpFromJson.seed,
            minSupport = minSupportOpt ?: hpFromJson.minSupport,
            maxSupport = maxSupportOpt ?: hpFromJson.maxSupport,
            spearmanThreshold =
                spearmanThresholdOpt ?: defaultSpearmanThreshold
        )

        // re-evolve with the stop settings of the original run (older logs: defaults)
        metadata.stopCriterion?.let { stopParams = it }
        metadata.multimodality?.let { org.jetbrains.bio.qfarm.params.multimodalityParams = it }
        metadata.finalFront?.let { org.jetbrains.bio.qfarm.params.finalFrontParams = it }
        metadata.dedupe?.let { org.jetbrains.bio.qfarm.params.dedupeParams = it }

        outputParams = outputParams.copy(
            svgMaxNodes = svgMaxNodesOpt ?: outputParams.svgMaxNodes,
            outDir = outOpt ?: outputParams.outDir
        )

        initEnvironment(
            dataPath = dataPath,
            rhsName = rhsName,
            rhsRange = rhsRange,
            rhsPercentiles = rhsPercentiles,
            rhsOrigin = rhsOrigin
        )

        // support limits on this data (#89): the search's row counts, or the same share of this data
        if (supportFrom == "scale") {
            val nSearch = metadata.nRows ?: throw CliktError(
                "--support-from scale needs the search's row count, but $rulesPath does not record it " +
                        "(written by an older QFARM). Use --support-from search (the default) or rerun the search."
            )
            val nHere = datasetWithHeader.labels.size
            val f = nHere.toDouble() / nSearch
            val minS = minSupportOpt ?: max(1, (hpFromJson.minSupport * f).roundToInt())
            val maxS = maxSupportOpt
                ?: if (hpFromJson.maxSupport >= nSearch) hpFromJson.maxSupport
                else max(minS, (hpFromJson.maxSupport * f).roundToInt())
            hp = hp.copy(minSupport = minS, maxSupport = maxS)
            echo("Support limits scaled to this data ($nHere rows here, $nSearch in the search): " +
                    "min ${hpFromJson.minSupport} -> $minS, max ${hpFromJson.maxSupport} -> $maxS")
        }

        // every attribute used by the rules must be a loaded column of the validation data
        val missing = loaded.rules.flatMap { it.rule }.distinct().filter { it !in columnNames }
        if (missing.isNotEmpty()) {
            val ignored = datasetWithHeader.ignoredColumns
            throw com.github.ajalt.clikt.core.CliktError(
                "${missing.size} column(s) used by the rules are not usable in $dataPath:\n" +
                        missing.take(20).joinToString("\n") { n -> "  $n: " + (ignored[n] ?: "not in the file") } +
                        (if (missing.size > 20) "\n  ... and ${missing.size - 20} more" else "") +
                        "\nQFARM drops a column with any non-numeric cell (e.g. NA); clean those columns or their rows."
            )
        }

        runValidation(loaded, skipFailedChildren)
    }
}

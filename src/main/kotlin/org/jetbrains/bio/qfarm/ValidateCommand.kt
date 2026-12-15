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
        val rhsRange = metadata.rhs.low to metadata.rhs.high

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

        outputParams = outputParams.copy(svgMaxNodes = svgMaxNodesOpt ?: outputParams.svgMaxNodes)

        initEnvironment(
            dataPath = dataPath,
            rhsName = rhsName,
            rhsRange = rhsRange,
            rhsOrigin = "The original run's RHS range (absolute values)"
        )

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

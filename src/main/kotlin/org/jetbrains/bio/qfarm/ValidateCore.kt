package org.jetbrains.bio.qfarm

import org.jetbrains.bio.qfarm.evaluation.random.generateAnalyticalRandomAucBaseline
import org.jetbrains.bio.qfarm.evolution.validate.reevaluateTree
import org.jetbrains.bio.qfarm.logger.InitialRuntimeEstimator
import org.jetbrains.bio.qfarm.logger.ValidationProgressLogger
import org.jetbrains.bio.qfarm.output.OutputManager
import org.jetbrains.bio.qfarm.output.fronts.buildExportRows
import org.jetbrains.bio.qfarm.output.fronts.exportAllRuleFormats
import org.jetbrains.bio.qfarm.output.logs.RuleTreeJsonWriter
import org.jetbrains.bio.qfarm.output.tree.RULE_TREE_ROOT
import org.jetbrains.bio.qfarm.output.tree.exportLeafRules
import org.jetbrains.bio.qfarm.output.tree.drawTreeSvg
import org.jetbrains.bio.qfarm.output.tree.writeTreeDot
import org.jetbrains.bio.qfarm.output.validate.writeTxtValidated
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.util.validate.LoadedRulesFile
import java.io.File

fun runValidation(
    loaded: LoadedRulesFile
) {
    val start =
        System.nanoTime()

    val timestamp =
        java.time.LocalDateTime.now()
            .format(
                java.time.format.DateTimeFormatter.ofPattern(
                    "yyyyMMdd_HHmmss"
                )
            )

    OUTPUT = OutputManager(
        baseDir =
            File("results"),
        runName =
            "validation_${hp.runName}_$timestamp"
    )

    OUTPUT.init()
    org.jetbrains.bio.qfarm.evaluation.fronts.FrontMetrics.reset()
    org.jetbrains.bio.qfarm.evolution.coverage.CoveredRowsCache.reset()


    RULE_JSON_WRITER =
        RuleTreeJsonWriter(
            OUTPUT.logFile
        )

    RULE_JSON_WRITER.writeMetadata(
        rhs =
            loaded.metadata.rhs,
        hp =
            hp
    )

    RULE_TREE_ROOT.children.clear()
    RULE_TREE_ROOT.steps.clear()

    VALIDATION_PROGRESS =
        ValidationProgressLogger(
            randomBaselineColumns =
                hp.randomAucBaselineColumns,

            // first estimates (until rules have been timed), as in search
            initialEvolutionSeconds =
                InitialRuntimeEstimator.fullEvolutionSeconds(
                    datasetRows = datasetWithHeader.labels.size,
                    population = hp.popSizeFull,
                    generations = hp.maxGenFull
                ),

            initialValidationSeconds =
                0.1,

            initialRandomAucSeconds =
                InitialRuntimeEstimator.randomAucSeconds(
                    datasetRows = datasetWithHeader.labels.size,
                    randomAucColumns = hp.randomAucBaselineColumns
                ),

            initialFinalizationSeconds =
                1.0
        )

    /*
     * Depth is exactly the number of attributes in each rule.
     * It starts from 1.
     */
    VALIDATION_PROGRESS.runStarted(
        ruleDepths =
            loaded.rules.map {
                it.rule.size
            }
    )

    generateAnalyticalRandomAucBaseline(
        nShuffles =
            hp.randomAucBaselineColumns
    )

    VALIDATION_PROGRESS.randomBaselineFinished()

    reevaluateTree(
        loaded.rules
    )

    /*
     * All rule evolutions and validation checks are complete.
     */
    VALIDATION_PROGRESS.validationFinished()

    exportLeafRules(
        RULE_TREE_ROOT,
        datasetWithHeader
    )

    val treeDotWritten = writeTreeDot(RULE_TREE_ROOT, datasetWithHeader.header, OUTPUT.treeDot, OUTPUT.treeSvg)

    val (rows, idToNode) =
        buildExportRows(
            RULE_TREE_ROOT,
            columnNames
        )

    exportAllRuleFormats(rows)

    writeTxtValidated(
        rows =
            rows,
        idToNode =
            idToNode,
        originalRows =
            loaded.rules,
        datasetName =
            File(
                hp.dataPath ?: ""
            ).name,
        previousRunName =
            loaded.metadata
                .hyperparameters
                .runName,
        file =
            OUTPUT.rulesTreeValidatedTxt
    )

    val elapsed =
        (
                System.nanoTime() -
                        start
                ) / 1_000_000_000.0

    println(
        "\nVALIDATION RUNTIME: $elapsed s"
    )

    RULE_JSON_WRITER.writeSummary(
        runtimeSeconds =
            elapsed,
        runName =
            hp.runName
    )

    RULE_JSON_WRITER.close()


    // Last, so that a missing or failing Graphviz cannot affect the other result files.
    drawTreeSvg(treeDotWritten, RULE_TREE_ROOT, OUTPUT.treeDot, OUTPUT.treeSvg)

    VALIDATION_PROGRESS.runFinished()
}

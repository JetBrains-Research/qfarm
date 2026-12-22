package org.jetbrains.bio.qfarm

import org.jetbrains.bio.qfarm.evaluation.random.generateAnalyticalRandomAucBaseline
import org.jetbrains.bio.qfarm.evolution.EvolutionTotals
import org.jetbrains.bio.qfarm.evolution.search.treeTraversal
import org.jetbrains.bio.qfarm.output.OutputManager
import org.jetbrains.bio.qfarm.output.export.writeTreeJsonl
import org.jetbrains.bio.qfarm.output.logs.RHS
import org.jetbrains.bio.qfarm.output.tree.RULE_TREE_ROOT
import org.jetbrains.bio.qfarm.output.logs.RuleTreeJsonWriter
import org.jetbrains.bio.qfarm.output.fronts.buildExportRows
import org.jetbrains.bio.qfarm.output.fronts.exportAllRuleFormats
import org.jetbrains.bio.qfarm.output.tree.exportLeafRules
import org.jetbrains.bio.qfarm.output.tree.drawTreeSvg
import org.jetbrains.bio.qfarm.output.tree.writeTreeDot
import org.jetbrains.bio.qfarm.params.BLUE
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.params.stopParams
import java.io.File


fun runSearch() {
    val start = System.nanoTime()
    val startedAt = java.time.Instant.now()

    val timestamp = java.time.LocalDateTime.now()
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))

    OUTPUT = OutputManager(
        baseDir = File(org.jetbrains.bio.qfarm.params.outputParams.outDir),
        runName = "${hp.runName}_$timestamp"
    )
    OUTPUT.init()


    EvolutionTotals.reset()
    org.jetbrains.bio.qfarm.evaluation.fronts.FrontMetrics.reset(fromFitness = true)
    org.jetbrains.bio.qfarm.evolution.coverage.CoveredRowsCache.reset()
    org.jetbrains.bio.qfarm.evolution.coverage.EpochTotals.reset()
    org.jetbrains.bio.qfarm.evolution.coverage.CheapEpochTotals.reset()
    org.jetbrains.bio.qfarm.evolution.search.ScanTotals.reset()

    PROGRESS.runStarted()

    generateAnalyticalRandomAucBaseline(nShuffles = hp.randomAucBaselineColumns)

    PROGRESS.randomBaselineFinished()

    RULE_JSON_WRITER = RuleTreeJsonWriter(OUTPUT.logFile)

    RULE_JSON_WRITER.writeMetadata(
        rhs = RHS(columnNames[rightAttrIndex], rightGene.lowerBound, rightGene.upperBound,
            given = org.jetbrains.bio.qfarm.params.rhsSpec),
        hp,
        nRows = datasetWithHeader.labels.size
    )

    val emptyPrefix: MutableList<Int> = mutableListOf()
    treeTraversal(emptyPrefix)

    PROGRESS.treeSearchFinished()

    exportLeafRules(
        RULE_TREE_ROOT,
        datasetWithHeader
    )

    TOPRULES.forEach { rule ->
        println()
        rule.forEach { idx ->
            print(
                " + ${BLUE}${columnNames[idx]}${RESET}"
            )
        }
    }

    val treeDotWritten = writeTreeDot(RULE_TREE_ROOT, datasetWithHeader.header, OUTPUT.treeDot, OUTPUT.treeSvg)

    // node ids and rows once, for final_rules_table.csv, final_rules_summary.txt and tree.jsonl
    val (exportRows, idToNode) = buildExportRows(RULE_TREE_ROOT, columnNames)
    exportAllRuleFormats(exportRows)

    val elapsed = (System.nanoTime() - start) / 1_000_000_000.0
    println("\nTOTAL RUNTIME: $elapsed s")

    writeTreeJsonl(RULE_TREE_ROOT, OUTPUT.treeJsonl, startedAt, elapsed, idToNode)

    RULE_JSON_WRITER.writeSummary(
        runtimeSeconds = elapsed,
        runName = hp.runName
    )

    RULE_JSON_WRITER.close()


    // Last, so that a missing or failing Graphviz cannot affect the other result files.
    drawTreeSvg(treeDotWritten, RULE_TREE_ROOT, OUTPUT.treeDot, OUTPUT.treeSvg)

    PROGRESS.runFinished()

}

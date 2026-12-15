package org.jetbrains.bio.qfarm.evolution.validate

import org.jetbrains.bio.qfarm.VALIDATION_PROGRESS
import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.compare.extractBarsFromLabel
import org.jetbrains.bio.qfarm.compare.smoothedSpearmanPerNode
import org.jetbrains.bio.qfarm.evolution.ScoredFront
import org.jetbrains.bio.qfarm.logger.ValidationRuleTiming
import org.jetbrains.bio.qfarm.output.logs.RuleTreeRow
import org.jetbrains.bio.qfarm.output.logs.recordStep
import org.jetbrains.bio.qfarm.params.CYAN
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.util.readLHS

/**
 * Re-evolves the rules of a previous run on the current dataset, in the order given by
 * [org.jetbrains.bio.qfarm.util.validate.loadRulesJson]: by depth, then by creation time
 * (breadth-first), so a parent always comes before its children.
 *
 * Siblings (rules with the same parent) only need the parent's front, so they are evaluated
 * together in parallel, as in search: evolution, ROC test and plots, when the first of them is
 * reached. Recording (tree, log.jsonl, failures, progress) then stays one rule at a time in
 * that order, so the outputs are written in the same order as before.
 */
fun reevaluateTree(
    rows: List<RuleTreeRow>,
    /** --skip-failed-children: rules with a failed ancestor are not re-evolved and not recorded (PARENT_FAIL anyway). */
    skipFailedChildren: Boolean = false
): List<List<Int>> {
    val skipped = mutableListOf<List<Int>>()
    val frontMap =
        mutableMapOf<List<Int>, ScoredFront>()

    val failureMap =
        mutableMapOf<List<Int>, String>()

    // Bonferroni divisor of the level-1 test: the depth-1 rules validated (the tests run on the new data),
    // deliberately not search's number of evolved depth-1 candidates (README, validation_summary.txt)
    val level1TestCount =
        rows.count { row ->
            row.rule.size == 1
        }

    val decodedRows =
        rows.map { row -> row to decodeRule(row) }

    val evaluated =
        mutableMapOf<List<Int>, EvaluatedRule>()

    for ((row, decoded) in decodedRows) {

        val ancestorFailure = failureMap[decoded.prefix]
        if (skipFailedChildren && ancestorFailure != null && ancestorFailure != "OK") {
            failureMap[decoded.attrs] = "PARENT_FAIL"
            skipped += decoded.attrs
            println("\n$CYAN ⏭  Skipped (an ancestor failed, --skip-failed-children): ${readLHS(decoded.attrs)} $RESET")
            VALIDATION_PROGRESS.ruleSkipped(decoded.attrs.size)
            continue
        }

        if (decoded.attrs !in evaluated) {
            // the first rule of a depth: all parents (one depth up) are recorded, so the whole depth runs at once.
            // Rules that --skip-failed-children will skip are left out (their parent's verdict is known now).
            val depthRules =
                decodedRows.asSequence().map { it.second }
                    .filter { it.attrs.size == decoded.attrs.size && it.attrs !in evaluated }
                    .filter { d ->
                        val f = failureMap[d.prefix]
                        !(skipFailedChildren && f != null && f != "OK")
                    }
                    .distinctBy { it.attrs }
                    .toList()

            evaluated +=
                evaluateLevel(
                    groups = depthRules.groupBy { it.prefix },
                    frontMap = frontMap,
                    level1TestCount = level1TestCount
                )
        }

        val ruleStartNano =
            System.nanoTime()

        val e =
            evaluated.getValue(decoded.attrs)

        val depth =
            decoded.attrs.size

        val ruleLabel =
            readLHS(decoded.attrs)

        val isLevel1 =
            decoded.prefix.isEmpty()

        println(
            "\n$CYAN 🔬 Re-evaluating: " +
                    "$ruleLabel $RESET"
        )

        val parent =
            resolveParent(
                decoded.prefix,
                frontMap
            )

        val front = e.front
        val delong = e.delong
        val auc = e.auc
        val randomAucP = e.randomAucP
        val randomAucAdjustedP = e.randomAucAdjustedP
        val evolutionSeconds = e.evolutionSeconds

        frontMap[decoded.attrs] =
            front

        val rocPass =
            if (isLevel1) {
                randomAucAdjustedP!! <
                        hp.alphaThreshold
            } else {
                delong!!.pOneSided <
                        hp.alphaThreshold
            }

        val node =
            recordStep(
                prefix =
                    decoded.prefix,
                addition =
                    decoded.addition,
                scoredFront =
                    front,
                parentScoredFront =
                    parent.scored,
                meta =
                    e.meta,
                prerendered =
                    e.plots
            )

        // ============================================================
        // Attribute match
        // ============================================================

        val expectedAttributes =
            decoded.attrs
                .map { columnNames[it] }
                .toSet()

        val actualAttributes =
            extractBarsFromLabel(
                node.label
            ).keys

        val missing =
            expectedAttributes -
                    actualAttributes

        val hasMissing =
            missing.isNotEmpty()

        // ============================================================
        // Distribution distance
        // ============================================================

        val distributionResult =
            if (!hasMissing) {
                smoothedSpearmanPerNode(
                    oldLabel =
                        row.label,
                    newLabel =
                        node.label,
                    threshold =
                        hp.spearmanThreshold,
                    sigma =
                        1.0,
                    radius =
                        2
                )
            } else {
                null
            }

        val distributionDistance =
            distributionResult?.distance

        val distributionThreshold =
            distributionResult?.threshold

        val distributionPass =
            distributionResult?.pass ?: false

        // ============================================================
        // Failure calculation
        // ============================================================

        val baseFailure =
            when {
                hasMissing ->
                    "MISSING:${
                        missing.joinToString(",")
                    }"

                !rocPass ->
                    "ROC_FAIL"

                !distributionPass ->
                    "DIST_FAIL"

                else ->
                    "OK"
            }

        val parentFailure =
            failureMap[decoded.prefix]

        val finalFailure =
            when {
                parentFailure != null &&
                        parentFailure != "OK" ->
                    "PARENT_FAIL"

                else ->
                    baseFailure
            }

        val validated =
            finalFailure == "OK"

        failureMap[decoded.attrs] =
            finalFailure

        // ============================================================
        // Metadata enrichment
        // ============================================================

        val last =
            node.steps.last()

        val enrichedStep =
            last.copy(
                meta =
                    last.meta +
                            mapOf(
                                "validation" to validated,
                                "failure" to finalFailure,

                                "distributionMetric" to
                                        "smooth+spearman",
                                "distributionDistance" to
                                        distributionDistance,
                                "distributionThreshold" to
                                        distributionThreshold,

                                "aucValidationMode" to
                                        if (isLevel1) {
                                            "random-auc-baseline"
                                        } else {
                                            "delong-parent"
                                        },

                                "randomAucP" to
                                        randomAucP,
                                "randomAucAdjustedP" to
                                        randomAucAdjustedP
                            )
            )

        node.steps[node.steps.lastIndex] =
            enrichedStep

        // ============================================================
        // Debug output
        // ============================================================

        if (isLevel1) {
            println(
                "Level-1 random AUC test: " +
                        "auc=${"%.4f".format(auc)} " +
                        "raw p=${"%.4g".format(randomAucP)} " +
                        "adj p=${
                            "%.4g".format(
                                randomAucAdjustedP
                            )
                        } → " +
                        if (rocPass) {
                            "PASS"
                        } else {
                            "FAIL"
                        }
            )
        } else {
            println(
                "ROC p=${delong!!.pOneSided} → " +
                        if (rocPass) {
                            "PASS"
                        } else {
                            "FAIL"
                        }
            )
        }

        if (distributionResult != null) {
            println(
                "SmoothSpearman distance=" +
                        "${distributionResult.distance}, " +
                        "threshold=" +
                        "${distributionResult.threshold} → " +
                        if (distributionPass) {
                            "PASS"
                        } else {
                            "FAIL"
                        }
            )
        }

        if (finalFailure == "PARENT_FAIL") {
            println(
                "⚠️ Inherited failure from parent"
            )
        }

        // ============================================================
        // Progress update
        // ============================================================

        // the parallel part is counted in evolutionSeconds; this is the serial part only
        val validationSeconds =
            (
                    System.nanoTime() -
                            ruleStartNano
                    ) / 1_000_000_000.0

        VALIDATION_PROGRESS.ruleFinished(
            ValidationRuleTiming(
                depth =
                    depth,
                rule =
                    ruleLabel,

                evolutionSeconds =
                    evolutionSeconds,
                validationSeconds =
                    validationSeconds,

                validated =
                    validated,
                failure =
                    finalFailure
            )
        )
    }
    return skipped
}

package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.OUTPUT
import org.jetbrains.bio.qfarm.output.rules.FullRuleRow
import org.jetbrains.bio.qfarm.output.rules.extractFullRows
import org.jetbrains.bio.qfarm.output.rules.writeFullTsv
import org.jetbrains.bio.qfarm.util.DatasetWithHeader

fun collectLeaves(root: RuleTreeNode): List<RuleTreeNode> {
    val leaves = mutableListOf<RuleTreeNode>()

    fun dfs(node: RuleTreeNode) {
        if (node.children.isEmpty()) {
            leaves += node
        } else {
            node.children.forEach { dfs(it) }
        }
    }

    dfs(root)
    return leaves
}

fun exportLeafRules(
    root: RuleTreeNode,
    dataset: DatasetWithHeader
) {
    val file = OUTPUT.reprRulesFile

    // leaves are independent: computed in parallel, written in the original leaf order
    val allRows: List<FullRuleRow> = collectLeaves(root).parallelStream().map { leaf ->
        val step = leaf.steps.lastOrNull() ?: return@map emptyList<FullRuleRow>()
        val fullPath = step.prefix + step.addition

        val scoredFront = step.scoredFront
        if (scoredFront.front.isEmpty) return@map emptyList<FullRuleRow>()

        extractFullRows(
            scoredFront,
            dataset,
            step.meta,
            fullPath
        )
    }.toList().flatten()

    writeFullTsv(allRows, file)
}

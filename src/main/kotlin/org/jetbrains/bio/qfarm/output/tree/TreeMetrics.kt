package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.params.hp

/** The node's AUC as stored in its meta (the value of tree.jsonl `auc`); null for the root. */
fun nodeAuc(node: RuleTreeNode): Double? {
    return node.steps.lastOrNull()
        ?.meta
        ?.get("auc")
        ?.toString()
        ?.toDoubleOrNull()
}

/** AUC of every node of the tree that has one. */
fun nodeAucs(root: RuleTreeNode): Map<RuleTreeNode, Double> {
    val result = mutableMapOf<RuleTreeNode, Double>()

    fun walk(node: RuleTreeNode) {
        nodeAuc(node)?.let { result[node] = it }
        node.children.forEach { walk(it) }
    }

    walk(root)
    return result
}

fun pValue(node: RuleTreeNode): Double? {
    return node.steps.lastOrNull()
        ?.meta
        ?.get("pValue")
        ?.toString()
        ?.toDoubleOrNull()
}

/** p below `--alpha-threshold`, the threshold search and validate decide with; null without a p-value. */
fun isSignificant(node: RuleTreeNode): Boolean? {
    return pValue(node)?.let { it < hp.alphaThreshold }
}

package org.jetbrains.bio.qfarm.output.tree

fun buildTooltip(
    node: RuleTreeNode,
    header: List<String>
): String {

    val name = node.additionAttrIndex?.let {
        header.getOrNull(it) ?: "attr#$it"
    } ?: "START"

    val auc = nodeAuc(node)

    val p = pValue(node)

    return buildString {
        append("Addition: $name")

        if (auc != null) {
            append("\nAUC = ${"%.4f".format(auc)}")
        }

        if (p != null) {
            append("\np-value = ${"%.6f".format(p)}")
            append(if (isSignificant(node) == true) " (✓ significant)" else " (✗ ns)")
        }
    }
}

package org.jetbrains.bio.qfarm.output.tree

/**
 * Fill colour of a node in full_tree.svg: root blue, not significant red; significant nodes are
 * shaded from light to orange by their AUC, scaled over the AUCs of the significant nodes.
 */
fun nodeFillColor(
    node: RuleTreeNode,
    aucs: Map<RuleTreeNode, Double>,
    scale: AucScale = aucScaleOf(aucs)
): String {

    if (node.additionAttrIndex == null) {
        return "#EEF6FF80"
    }

    if (isSignificant(node) == false) {
        return "#FFCCCC80"
    }

    val min = scale.min
    val range = scale.range

    val t = (((aucs[node] ?: min) - min) / range).coerceIn(0.0, 1.0)

    fun lerp(a: Int, b: Int): Int =
        a + (t * (b - a)).toInt()

    val r = lerp(0xFF, 0xFF)
    val g = lerp(0xFB, 0x8C)
    val b = lerp(0xF2, 0x00)

    return String.format("#%02X%02X%02X80", r, g, b)
}

/** Smallest AUC of the significant nodes and the AUC range used for shading; computed once per tree. */
class AucScale(val min: Double, val range: Double)

fun aucScaleOf(aucs: Map<RuleTreeNode, Double>): AucScale {
    val values = aucs.filterKeys { isSignificant(it) != false }.values
    val min = values.minOrNull() ?: 0.0
    val max = values.maxOrNull() ?: 1.0
    return AucScale(min, (max - min).takeIf { it > 0 } ?: 1.0)
}

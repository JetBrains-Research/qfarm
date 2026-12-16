package org.jetbrains.bio.qfarm.output.validate

import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.compare.RAMP
import org.jetbrains.bio.qfarm.compare.extractBarsFromLabel
import org.jetbrains.bio.qfarm.output.tree.RuleTreeNode

fun centeredMissingBar(width: Int = 20, text: String = "...MISSING..."): String {
    val textLen = text.length

    val left = (width - textLen) / 2
    val right = width - textLen - left

    return "|" + " ".repeat(left) + text + " ".repeat(right) + "|"
}

fun buildPlotsWithMissing(
    label: String?,
    expectedAttrs: List<String>,
    rowColor: String
): String {

    val current = extractBarsFromLabel(label)

    val parts = mutableListOf<String>()

    for (attr in expectedAttrs) {
        val bar = current[attr]

        if (bar != null) {
            val barStr = "|" + bar.joinToString("") { RAMP[it].toString() } + "|"
            parts += "$attr:$barStr"
        } else {
            val emptyBar = centeredMissingBar()
            parts += "$attr:${Ansi.BG_RED}${Ansi.WHITE}${Ansi.BOLD}$emptyBar${Ansi.RESET}$rowColor"
        }
    }

    return parts.joinToString("  AND  ")
}

fun collectAttrs(node: RuleTreeNode): List<String> {
    val attrs = mutableListOf<String>()
    var current: RuleTreeNode? = node

    while (current != null) {
        val idx = current.additionAttrIndex ?: break
        attrs += columnNames[idx]
        current = current.parent
    }

    return attrs.reversed()
}

/** Validation verdict of a node: status (OK, MISSING:..., ROC_FAIL, DIST_FAIL, PARENT_FAIL) and smoothed-Spearman distance. */
data class Verdict(val status: String, val distance: Double?)

fun verdictOf(node: RuleTreeNode): Verdict {
    val meta = node.steps.lastOrNull()?.meta
    val failure = meta?.get("failure") as? String ?: "OK"
    val validated = meta?.get("validation") as? Boolean ?: true
    return Verdict(if (validated) "OK" else failure, meta?.get("distributionDistance") as? Double)
}

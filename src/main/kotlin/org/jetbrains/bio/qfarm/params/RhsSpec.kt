package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable
import org.jetbrains.bio.qfarm.rightGene
import org.jetbrains.bio.qfarm.output.fronts.formatNumber
import kotlin.math.roundToInt

/**
 * How the user gave the RHS range: [option] is "--rhs-range" or "--rhs-range-percentile", [value] what followed it
 * (e.g. "30,MAX" or "80,100"). Stored in log.jsonl so that `validate --rhs-from recompute` can apply the same request
 * to new data (issues #39, #89). Null in logs written before it was stored.
 */
@Serializable
data class RhsSpec(val option: String, val value: String) {
    val isPercentile: Boolean get() = option == PERCENTILE_OPTION

    companion object {
        const val RANGE_OPTION = "--rhs-range"
        const val PERCENTILE_OPTION = "--rhs-range-percentile"
    }
}

/**
 * The RHS request this run applied: search = the command line; validate = the search's request with
 * `--rhs-from recompute`, null with the default `--rhs-from search` (the search's absolute bounds are applied).
 */
var rhsSpec: RhsSpec? = null

/**
 * The RHS line of final_rules_summary.txt and validation_summary.txt (issue #48): the values the user gave come
 * first. Percentiles first only when the range was requested as percentiles on this data; otherwise the absolute
 * bounds, with where they fall in this dataset.
 */
fun rhsSummaryLine(attribute: String?): String {
    val pLo = rightGene.pLeft.roundToInt()
    val pHi = rightGene.pRight.roundToInt()
    val lo = formatNumber(rightGene.lowerBound)
    val hi = formatNumber(rightGene.upperBound)
    return if (rhsSpec?.isPercentile == true) "$attribute ∈ [$pLo%, $pHi%], i.e. [$lo, $hi]"
    else "$attribute ∈ [$lo, $hi], i.e. $pLo% to $pHi% of this dataset"
}

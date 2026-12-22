package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/** How the cheap phase ranks the candidate additions of a node (--cheap-phase). */
@Serializable
enum class CheapPhase {
    /** A short evolution per candidate (--evo-cheap-pop, --evo-cheap-gen), with cheap online epochs. */
    EVOLUTION,

    /** An exact scan of windows and boxes per candidate (see `evaluation/scan/CheapScan.kt`), with the same epochs. */
    SCAN
}

/**
 * Settings of the cheap phase. With [phase] SCAN every candidate `prefix + attr` is ranked by boxes found by an exact
 * scan instead of a cheap evolution:
 *  - depth 1: the best window of rows per window size along the attribute (row resolution, equal values never split);
 *  - depth 2+: all boxes of a percentile grid over the attributes, plus windows of the new attribute inside up to
 *    [parentRules] rules of the parent's front (row resolution on the new attribute);
 *  - the online epochs of the cheap evolutions (coverage test, weights, acceptance, --max-epochs-cheap) run on the
 *    boxes: a later epoch scans again with weighted positives;
 *  - with [seeds], the boxes seed the first population of the candidate's full evolution.
 */
@Serializable
data class CheapScanParams(
    val phase: CheapPhase = CheapPhase.EVOLUTION,
    /** Depth 2+: parent rules whose rows are scanned for windows of the new attribute (0 = grid boxes only). */
    val parentRules: Int = 8,
    /** Depth 2+ grid: bins per attribute = (rows / rowsPerCell)^(1/d), between 2 and [maxBins]. */
    val rowsPerCell: Int = 8,
    val maxBins: Int = 20,
    /** Window sizes tried from min to max support (best window per size); 0 = `hp.popSizeFull`, the old behaviour. */
    val windowSizes: Int = 0,
    /** Up to this many distinct values, every window of whole value groups is tried (above: best window per size, snapped). */
    val groupEnumerationLimit: Int = 64,
    /**
     * Boxes kept per scan epoch, evenly spread over the (support, confidence) Pareto staircase. The staircase holds
     * hundreds of nested boxes a few rows apart; fitting weights to all of them dominated the scan's time.
     */
    val maxBoxes: Int = 40,
    /** The scan boxes seed the full evolution (at most a third of its population). */
    val seeds: Boolean = true,
) {
    init {
        require(parentRules >= 0) { "parentRules must be >= 0, was $parentRules" }
        require(rowsPerCell >= 1) { "rowsPerCell must be >= 1, was $rowsPerCell" }
        require(maxBins >= 2) { "maxBins must be >= 2, was $maxBins" }
        require(windowSizes >= 0) { "windowSizes must be >= 0, was $windowSizes" }
        require(maxBoxes >= 2) { "maxBoxes must be >= 2, was $maxBoxes" }
        require(groupEnumerationLimit >= 1) { "groupEnumerationLimit must be >= 1, was $groupEnumerationLimit" }
    }

    val scan: Boolean get() = phase == CheapPhase.SCAN
}

/** Active settings; mutable so that the CLI (search) can set them. */
var cheapScanParams = CheapScanParams()

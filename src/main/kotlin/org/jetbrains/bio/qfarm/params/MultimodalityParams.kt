package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/**
 * Settings of the online epochs. Every evolution runs them after its first epoch: full evolutions up to [maxEpochs],
 * cheap ones up to [cheapMaxEpochs]. One NSGA-II front of nested boxes often covers only one region of positives;
 * later epochs look for the regions the rules miss.
 *
 * After an epoch:
 *  1. explained-ness of each positive row = the best (LB - base) / (bestLB - base) over the accepted
 *     rules covering it, clipped to [0, 1], where LB is the Wilson lower bound of a rule's confidence
 *     ([wilsonZ]) and bestLB the largest LB among the accepted rules;
 *  2. front-fit coverage test: every row is predicted by the confidence of the most specific accepted rule
 *     covering it (the base rate if none); on a grid of equal-count percentile bins (k = (rows /
 *     [rowsPerCell])^(1/d) between [minBins] and [maxBins]), cells smoothed over their 3^d neighbourhood,
 *     a cell is flagged when its positives exceed the prediction by more than [wilsonZ] standard deviations
 *     and its rate beats the base rate; "something is left" when the excess of the largest connected
 *     flagged region beats that of each of [shuffles] label sets drawn from the predictions;
 *  3. if something is left: positive weights (1 - explained-ness)^[weightPower], the worst
 *     [seedFraction] of the population replaced by rules inside that region, another epoch;
 *  4. new rules are accepted only if their Wilson lower bound beats the base rate, and the epoch is
 *     dropped when it raises the AUC of the accepted rules (rows scored by the best lower bound of the
 *     rules covering them) by less than [minAucGain].
 * Nodes with more than [maxDimensions] attributes are not tested (one epoch).
 */
@Serializable
data class MultimodalityParams(
    val maxEpochs: Int = 4,
    val weightPower: Double = 2.0,
    val shuffles: Int = 19,
    val wilsonZ: Double = 1.645,
    val minAucGain: Double = 0.005,
    val seedFraction: Double = 1.0 / 3.0,
    val maxDimensions: Int = 3,
    val rowsPerCell: Int = 8,
    val minBins: Int = 4,
    val maxBins: Int = 20,
    /** Cap on the epochs of one cheap evolution (--max-epochs-cheap). */
    val cheapMaxEpochs: Int = 2,
) {
    init {
        require(maxEpochs >= 1) { "maxEpochs must be >= 1, was $maxEpochs" }
        require(cheapMaxEpochs >= 1) { "cheapMaxEpochs must be >= 1, was $cheapMaxEpochs" }
        require(weightPower > 0.0) { "weightPower must be > 0, was $weightPower" }
        require(shuffles >= 1) { "shuffles must be >= 1, was $shuffles" }
        require(wilsonZ > 0.0) { "wilsonZ must be > 0, was $wilsonZ" }
        require(minAucGain >= 0.0) { "minAucGain must be >= 0, was $minAucGain" }
        require(seedFraction in 0.0..1.0) { "seedFraction must be in [0, 1], was $seedFraction" }
        require(maxDimensions >= 1) { "maxDimensions must be >= 1, was $maxDimensions" }
        require(rowsPerCell >= 1 && minBins >= 2 && maxBins >= minBins) { "invalid grid settings" }
    }
}

/** Active settings; mutable so that the CLI (search) and validate can set them. */
var multimodalityParams = MultimodalityParams()

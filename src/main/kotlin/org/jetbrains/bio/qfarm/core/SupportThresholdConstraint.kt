package org.jetbrains.bio.qfarm.core

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.engine.Constraint
import io.jenetics.ext.moea.Vec
import io.jenetics.util.Factory
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.params.hp

/**
 * Fast constraint that enforces min/max support on the antecedent (X) only.
 * Avoids full metric evaluation, no boxing, thread-safe, and minimizes allocations.
 */
class SupportThresholdConstraint(
    private val genotypeFactory: Factory<Genotype<AttributeGene>>,
    private val oracle: CountingKdTreeOracle,
    private val minSupport: Int = hp.minSupport,
    private val maxSupport: Int = hp.maxSupport,
    private val maxAttempts: Int = 10,
    /**
     * Count the support with the oracle even for evaluated individuals. Needed when the fitness is
     * weighted (online epochs): its first objective is then the weighted support, not the row count.
     */
    private val rawSupportOnly: Boolean = false
) : Constraint<AttributeGene, Vec<DoubleArray>> {

    override fun test(individual: Phenotype<AttributeGene, Vec<DoubleArray>>): Boolean {
        if (individual.isEvaluated && !rawSupportOnly) {
            return individual.fitness().data()[0].toInt() in minSupport..maxSupport
        }
        // decided without the full count where possible (same answer as supportOf(...) in minSupport..maxSupport)
        return oracle.supportWithin(individual.genotype(), minSupport, maxSupport)
    }

    override fun repair(
        individual: Phenotype<AttributeGene, Vec<DoubleArray>>,
        generation: Long
    ): Phenotype<AttributeGene, Vec<DoubleArray>> {

        // the individual's own support is only needed when no replacement passes (computed then)
        fun sx0(): Int = if (individual.isEvaluated && !rawSupportOnly) {
            individual.fitness().data()[0].toInt()
        } else {
            oracle.supportOf(individual.genotype())
        }

        var bestGenotype: Genotype<AttributeGene>? = null
        var bestGap = Int.MAX_VALUE
        var attempts = 0

        while (attempts < maxAttempts) {
            val candidate = genotypeFactory.newInstance()

            if (oracle.supportWithin(candidate, minSupport, maxSupport)) {
                return Phenotype.of(candidate, generation)
            }

            // failing candidate: the exact count is needed to keep the one closest to the range
            val gap = gapToRange(oracle.supportOf(candidate), minSupport, maxSupport)

            if (gap < bestGap) {
                bestGap = gap
                bestGenotype = candidate
            }

            attempts++
        }

        return if (bestGenotype != null && gapToRange(sx0(), minSupport, maxSupport) > bestGap) {
            Phenotype.of(bestGenotype, generation)
        } else {
            individual
        }
    }
}

/** Distance from x to [lo, hi]; zero if inside. */
private fun gapToRange(x: Int, lo: Int, hi: Int): Int =
    when {
        x < lo -> lo - x
        x > hi -> x - hi
        else -> 0
    }
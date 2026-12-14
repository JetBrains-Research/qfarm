package org.jetbrains.bio.qfarm.core

import io.jenetics.Genotype
import io.jenetics.util.Factory
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig

fun createGenotypeFactory(
    cfg: RuleInitConfig
): Factory<Genotype<AttributeGene>> {
    return Factory {
        val antecedentChromosome = RuleSideChromosome.of(cfg)
        Genotype.of(antecedentChromosome)
    }
}

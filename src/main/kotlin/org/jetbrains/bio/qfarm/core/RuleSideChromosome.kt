package org.jetbrains.bio.qfarm.core

import io.jenetics.Chromosome
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig

/** The rule's left-hand side: one gene per attribute of [RuleInitConfig.fixedAttributes]. */
class RuleSideChromosome(
    private val genes: ISeq<AttributeGene>,
    private val cfg: RuleInitConfig
) : Chromosome<AttributeGene> {

    override fun gene(): AttributeGene = genes[0]
    override fun length(): Int = genes.size()
    override fun get(index: Int): AttributeGene = genes[index]
    override fun iterator(): MutableIterator<AttributeGene?> = genes.iterator()

    override fun isValid(): Boolean {
        // 1) All genes valid
        if (!genes.all { it.isValid() }) return false

        // 2) No duplicate attribute indices
        val seen = HashSet<Int>(genes.size())
        for (g in genes) if (!seen.add(g.attributeIndex)) return false

        // 3) At least one "active" gene
        return genes.any { !it.isDefault }
    }

    override fun newInstance(): Chromosome<AttributeGene> =
        of(cfg)

    override fun newInstance(genes: ISeq<AttributeGene>): Chromosome<AttributeGene> =
        RuleSideChromosome(genes, cfg)

    companion object {
        /** A random rule: one random gene per fixed attribute. */
        fun of(cfg: RuleInitConfig): RuleSideChromosome {

            val fixedIndices = cfg.fixedAttributes.toSet()

            val genes = mutableListOf<AttributeGene>()

            for (idx in fixedIndices) {
                val min = cfg.bounds[idx][0]
                val max = cfg.bounds[idx][1]
                genes += AttributeGene.of(idx, min, max, cfg)
            }

            require(genes.isNotEmpty()) {
                "Antecedent chromosome would be empty"
            }

            return RuleSideChromosome(ISeq.of(genes), cfg)
        }
    }

}

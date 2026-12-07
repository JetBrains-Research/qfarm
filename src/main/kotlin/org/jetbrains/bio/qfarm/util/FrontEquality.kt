package org.jetbrains.bio.qfarm.util

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Pareto
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.evolution.ScoredFront


// ---------------------- Pareto front (content-based equality) ----------------------

fun paretoFrontOf(
    population: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>
): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> {

    val uniqueByGenotype =
        population.asList()
            .distinctBy { it.genotype() }

    return Pareto.front(
        ISeq.of(uniqueByGenotype)
    ) { a, b ->
        a.fitness().compareTo(b.fitness())
    }
}

/**
 * Pareto front of parent ∪ child that keeps the rules of online epochs 2+ (multimodality): those rules cover
 * regions the first front missed and are dominated under raw (support, confidence) by design, so only the
 * epoch-1 rules of both fronts are merged and the later rules of both are added as they are.
 * [parentEpochs] / [childEpochs] give the epoch of each rule (null = all from epoch 1, the result is then
 * exactly paretoFrontOf(parent ∪ child)).
 */
fun mergeFronts(
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>?,
    parentEpochs: IntArray?,
    childFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    childEpochs: IntArray?
): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> {
    fun split(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, epochs: IntArray?) =
        if (epochs == null || epochs.size != front.size()) front.asList() to emptyList()
        else front.asList().filterIndexed { i, _ -> epochs[i] == 1 } to front.asList().filterIndexed { i, _ -> epochs[i] > 1 }

    val (childFirst, childLater) = split(childFront, childEpochs)
    val (parentFirst, parentLater) =
        if (parentFront == null) emptyList<Phenotype<AttributeGene, Vec<DoubleArray>>>() to emptyList() else split(parentFront, parentEpochs)

    return paretoFrontOf(ISeq.of(parentFirst + childFirst)).append(parentLater).append(childLater)
}

fun combinedParetoFront(
    parentScoredFront: ScoredFront?,
    childScoredFront: ScoredFront
): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> {

    val parentFront = parentScoredFront?.front?.takeIf { !it.isEmpty }

    return mergeFronts(
        parentFront, parentScoredFront?.evolution?.ruleEpochs,
        childScoredFront.front, childScoredFront.evolution?.ruleEpochs
    )
}

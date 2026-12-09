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
): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> = mergeFrontsWithEpochs(parentFront, parentEpochs, childFront, childEpochs).first

/**
 * [mergeFronts] plus the epoch of every rule of the merged front (the merged epoch-1 rules, then the
 * parent's and the child's later rules); the epochs are null when neither front carries epochs.
 */
fun mergeFrontsWithEpochs(
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>?,
    parentEpochs: IntArray?,
    childFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    childEpochs: IntArray?
): Pair<ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, IntArray?> {
    fun valid(front: ISeq<*>?, epochs: IntArray?) = front != null && epochs != null && epochs.size == front.size()
    fun split(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, epochs: IntArray?) =
        if (epochs == null || epochs.size != front.size()) front.asList() to emptyList()
        else front.asList().filterIndexed { i, _ -> epochs[i] == 1 } to front.asList().filterIndexed { i, _ -> epochs[i] > 1 }

    val (childFirst, childLater) = split(childFront, childEpochs)
    val (parentFirst, parentLater) =
        if (parentFront == null) emptyList<Phenotype<AttributeGene, Vec<DoubleArray>>>() to emptyList() else split(parentFront, parentEpochs)

    val first = paretoFrontOf(ISeq.of(parentFirst + childFirst))
    val merged = first.append(parentLater).append(childLater)
    val epochs = if (!valid(parentFront, parentEpochs) && !valid(childFront, childEpochs)) null else {
        fun later(front: ISeq<*>?, e: IntArray?) = if (valid(front, e)) e!!.filter { it > 1 } else emptyList()
        (List(first.size()) { 1 } + later(parentFront, parentEpochs) + later(childFront, childEpochs)).toIntArray()
    }
    return merged to epochs
}

fun combinedParetoFront(
    parentScoredFront: ScoredFront?,
    childScoredFront: ScoredFront
): ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> = combinedParetoFrontWithEpochs(parentScoredFront, childScoredFront).first

/** [combinedParetoFront] plus the epoch of each of its rules (see [mergeFrontsWithEpochs]). */
fun combinedParetoFrontWithEpochs(
    parentScoredFront: ScoredFront?,
    childScoredFront: ScoredFront
): Pair<ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, IntArray?> {

    val parentFront = parentScoredFront?.front?.takeIf { !it.isEmpty }

    return mergeFrontsWithEpochs(
        parentFront, parentScoredFront?.evolution?.ruleEpochs,
        childScoredFront.front, childScoredFront.evolution?.ruleEpochs
    )
}

package org.jetbrains.bio.qfarm.evolution

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.GLOBAL_ENV
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.params.PURPLE
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.YELLOW
import org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores
import org.jetbrains.bio.qfarm.params.RocComparisonMode
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.util.mergeFronts

fun topRange(
    attributes: List<Int>,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>?,
    phase: EvolutionPhase,
    /** Epoch of each rule of [parentFront] (online epochs); null when the parent ran one epoch. */
    parentEpochs: IntArray? = null,
    env: EvolutionEnvironment = GLOBAL_ENV,
    popSize: Int = hp.popSizeFull,
    generationCount: Int = hp.maxGenFull,
    label: String = "🏆"
): ScoredFront {

    println("\n${PURPLE}$label : SEARCHING FOR THE BEST RANGE OF ${attributes.map { idx -> env.columnNames[idx]}} ... $RESET")
    require(attributes.isNotEmpty()) { "attributes must not be empty." }

    val evolutionSeed = seedForEvolution(
        rootSeed = hp.seed,
        attributes = attributes,
        phase = phase
    )

    val oracle = CountingKdTreeOracle.fromDataset(
        dataset = env.datasetWithHeader,
        attributes = attributes,
        globalBounds = env.bounds,
        discreteInfo = env.discreteInfo,
        leafSize = 32
    )

    val run: EvolutionRun =
        oracle.use {
            runEvolution(
                fixedAttributes = attributes,
                popSize = popSize,
                generationCount = generationCount,
                parentFront = parentFront,
                env = env,
                oracle = it,
                evolutionSeed = evolutionSeed,
                phase = phase
            )
        }

    val front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> = run.front
    EvolutionTotals.add(run.stats)
    run.stats.epochs?.let { org.jetbrains.bio.qfarm.evolution.coverage.EpochTotals.add(it) }

    println("$PURPLE [🏁 Pareto front (all) has ${front.size()} solutions] $RESET")

    if (front.isEmpty) {
        println("$YELLOW [⚠️ No solutions matched the requested attributes. Returning empty result.] $RESET")
        return ScoredFront(front, doubleArrayOf(), run.stats)
    }

    val rocFront = when (hp.rocComparison) {
        RocComparisonMode.CHILD -> {
            front
        }

        RocComparisonMode.CHILD_PLUS_PARENT -> {
            if (parentFront == null || parentFront.isEmpty) {
                front
            } else {
                parentFront.append(front)
            }
        }

        RocComparisonMode.MERGE -> {
            if (parentFront == null || parentFront.isEmpty) {
                front
            } else {
                // rules of online epochs 2+ (parent's and child's) are kept: see mergeFronts
                mergeFronts(parentFront, parentEpochs, front, run.stats.ruleEpochs)
            }
        }
    }

    val scores = computeFrontScores(rocFront, env)

    return ScoredFront(front, scores, run.stats)
}

fun cheapTopRange(
    attributes: List<Int>,
    env: EvolutionEnvironment = GLOBAL_ENV,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.front,
    parentEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.evolution?.ruleEpochs
): ScoredFront {

    return topRange(
        attributes = attributes,
        parentFront = parentFront,
        parentEpochs = parentEpochs,
        phase = EvolutionPhase.CHEAP,
        env = env,
        popSize = hp.popSizeCheap,
        generationCount = hp.maxGenCheap,
        label = "⚡ CHEAP RANGE SEARCH"
    )
}

fun fullTopRange(
    attributes: List<Int>,
    env: EvolutionEnvironment = GLOBAL_ENV,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.front,
    parentEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.evolution?.ruleEpochs
): ScoredFront {

    return topRange(
        attributes = attributes,
        parentFront = parentFront,
        parentEpochs = parentEpochs,
        phase = EvolutionPhase.FULL,
        env = env,
        popSize = hp.popSizeFull,
        generationCount = hp.maxGenFull,
        label = "🏆 FULL SEARCH"
    )
}

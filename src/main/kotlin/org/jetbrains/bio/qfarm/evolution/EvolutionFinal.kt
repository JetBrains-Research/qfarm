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
import org.jetbrains.bio.qfarm.params.finalFrontParams
import org.jetbrains.bio.qfarm.evolution.selection.finalScores
import org.jetbrains.bio.qfarm.evolution.selection.selectFinalFront

fun topRange(
    attributes: List<Int>,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>?,
    phase: EvolutionPhase,
    /** Epoch of each rule of [parentFront] (online epochs); null when the parent ran one epoch. */
    parentEpochs: IntArray? = null,
    env: EvolutionEnvironment = GLOBAL_ENV,
    popSize: Int = hp.popSizeFull,
    generationCount: Int = hp.maxGenFull,
    label: String = "🏆",
    extraSeeds: List<org.jetbrains.bio.qfarm.evaluation.scan.ScanBox> = emptyList()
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

    // the tree also lists covered rows (coveredRows) for the epochs, the dedupe and the weight fit of this evolution
    org.jetbrains.bio.qfarm.evolution.coverage.RowListers.register(oracle)
    try {
        val rawRun: EvolutionRun =
            oracle.use {
                runEvolution(
                    fixedAttributes = attributes,
                    popSize = popSize,
                    generationCount = generationCount,
                    parentFront = parentFront,
                    env = env,
                    oracle = it,
                    evolutionSeed = evolutionSeed,
                    phase = phase,
                    extraSeeds = extraSeeds
                )
            }

        // --dedupe rows: duplicates removed from the final front of full evolutions (and of cheap ones with --dedupe-cheap on)
        val dd = org.jetbrains.bio.qfarm.params.dedupeParams
        val run = if (dd.final && (phase == EvolutionPhase.FULL || (phase == EvolutionPhase.CHEAP && dd.cheap))) {
            val keep = org.jetbrains.bio.qfarm.evolution.dedupe.dedupeFront(rawRun.front, rawRun.stats.ruleEpochs, dd, env)
            EvolutionRun(ISeq.of(keep.map { rawRun.front[it] }), rawRun.stats.copy(
                ruleEpochs = rawRun.stats.ruleEpochs?.takeIf { it.size == rawRun.front.size() }?.let { e -> IntArray(keep.size) { e[keep[it]] } },
                dedupeFinalRemoved = rawRun.front.size() - keep.size))
        } else rawRun
        val front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> = run.front
        EvolutionTotals.add(run.stats)
        run.stats.epochs?.let {
            if (phase == EvolutionPhase.FULL) org.jetbrains.bio.qfarm.evolution.coverage.EpochTotals.add(it)
            else org.jetbrains.bio.qfarm.evolution.coverage.CheapEpochTotals.add(it)
        }

        println("$PURPLE [🏁 Pareto front (all) has ${front.size()} solutions] $RESET")

        if (front.isEmpty) {
            println("$YELLOW [⚠️ No solutions matched the requested attributes. Returning empty result.] $RESET")
            return ScoredFront(front, doubleArrayOf(), run.stats)
        }

        val ff = finalFrontParams
        val stats = run.stats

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
                    mergeFronts(parentFront, parentEpochs, front, stats.ruleEpochs)
                }
            }
        }

        // --roc-score fitted / gain: weights of full evolutions, fitted once on the rules that score the rows (the node's rules
        // with --roc-comp c, parent + child / merged rules with cp / m); cheap ones are ranked below, by --cheap-score
        val fit = if (phase == EvolutionPhase.FULL && ff.active) selectFinalFront(rocFront, ff, env) else null
        val selection = fit?.let { if (rocFront === front) it else it.forNodeRules(rocFront, front) }

        val scores = when {
            fit != null -> finalScores(rocFront, ff, weights = fit.weights, env = env)
            // --cheap-score same: cheap candidates ranked with the full evolutions' score (all rules)
            phase == EvolutionPhase.CHEAP && ff.cheapScore && ff.score != org.jetbrains.bio.qfarm.params.RocScore.COUNT ->
                finalScores(rocFront, ff, env = env)
            else -> computeFrontScores(rocFront, env)
        }

        return ScoredFront(front, scores, stats, selection = selection)
    } finally {
        org.jetbrains.bio.qfarm.evolution.coverage.RowListers.unregister(oracle)
    }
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
    /** The parent's rules: seeds and ROC comparison. */
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.front,
    parentEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.evolution?.ruleEpochs,
    /** --cheap-phase scan: the candidate's scan boxes, extra seeds of the first population. */
    extraSeeds: List<org.jetbrains.bio.qfarm.evaluation.scan.ScanBox> = emptyList()
): ScoredFront {

    return topRange(
        attributes = attributes,
        parentFront = parentFront,
        parentEpochs = parentEpochs,
        phase = EvolutionPhase.FULL,
        env = env,
        popSize = hp.popSizeFull,
        generationCount = hp.maxGenFull,
        label = "🏆 FULL SEARCH",
        extraSeeds = extraSeeds
    )
}

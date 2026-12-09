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
    /** Parent's reported rules (ROC comparison modes that use the parent); differ from [parentFront] with --final-front. */
    parentReported: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? = parentFront,
    parentReportedEpochs: IntArray? = parentEpochs,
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

    val ph = phase.name
    val oracleStart = System.nanoTime()
    val oracle = CountingKdTreeOracle.fromDataset(
        dataset = env.datasetWithHeader,
        attributes = attributes,
        globalBounds = env.bounds,
        discreteInfo = env.discreteInfo,
        leafSize = 32
    )

    org.jetbrains.bio.qfarm.util.Timings.add("$ph.oracle_build", System.nanoTime() - oracleStart)
    val evoStart = System.nanoTime()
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
                phase = phase
            )
        }

    org.jetbrains.bio.qfarm.util.Timings.add("$ph.evolution_wall", System.nanoTime() - evoStart)
    // --dedupe: duplicates removed from the final front of full evolutions (null key: as before)
    val dd = org.jetbrains.bio.qfarm.params.dedupeParams
    val ddStart = System.nanoTime()
    val run = if (phase == EvolutionPhase.FULL && dd.final) {
        val keep = org.jetbrains.bio.qfarm.evolution.dedupe.dedupeFront(rawRun.front, rawRun.stats.ruleEpochs, dd, env)
        EvolutionRun(ISeq.of(keep.map { rawRun.front[it] }), rawRun.stats.copy(
            ruleEpochs = rawRun.stats.ruleEpochs?.takeIf { it.size == rawRun.front.size() }?.let { e -> IntArray(keep.size) { e[keep[it]] } },
            dedupeFinalRemoved = rawRun.front.size() - keep.size))
    } else rawRun
    if (run !== rawRun) org.jetbrains.bio.qfarm.util.Timings.add("$ph.dedupe.final", System.nanoTime() - ddStart)
    val allRules: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>> = run.front
    EvolutionTotals.add(run.stats)
    run.stats.epochs?.let {
        if (phase == EvolutionPhase.FULL) org.jetbrains.bio.qfarm.evolution.coverage.EpochTotals.add(it)
        else org.jetbrains.bio.qfarm.evolution.coverage.CheapEpochTotals.add(it)
    }

    println("$PURPLE [🏁 Pareto front (all) has ${allRules.size()} solutions] $RESET")

    if (allRules.isEmpty) {
        println("$YELLOW [⚠️ No solutions matched the requested attributes. Returning empty result.] $RESET")
        return ScoredFront(allRules, doubleArrayOf(), run.stats)
    }

    // --final-front / --roc-score: only for full evolutions; cheap ones keep all rules and the count score
    val ff = finalFrontParams
    val selStart = System.nanoTime()
    val selection = if (phase == EvolutionPhase.FULL && ff.active)
        selectFinalFront(allRules, run.stats.ruleEpochs, run.stats.populationSize, ff, env, dedupeDone = dd.final)
            .let { it.copy(seconds = (System.nanoTime() - selStart) / 1e9) } else null
    if (selection != null) org.jetbrains.bio.qfarm.util.Timings.add("$ph.final_front_selection_fit", System.nanoTime() - selStart)
    val front = selection?.front ?: allRules
    val stats = if (selection != null) run.stats.copy(ruleEpochs = selection.epochs) else run.stats
    if (selection != null && ff.mode != org.jetbrains.bio.qfarm.params.FinalFrontMode.ALL) {
        println("$PURPLE [final front: ${front.size()} of ${allRules.size()} rules reported (${ff.mode}, K=${selection.k})] $RESET")
    }

    val rocFront = when (hp.rocComparison) {
        RocComparisonMode.CHILD -> {
            front
        }

        RocComparisonMode.CHILD_PLUS_PARENT -> {
            if (parentReported == null || parentReported.isEmpty) {
                front
            } else {
                parentReported.append(front)
            }
        }

        RocComparisonMode.MERGE -> {
            if (parentReported == null || parentReported.isEmpty) {
                front
            } else {
                // rules of online epochs 2+ (parent's and child's) are kept: see mergeFronts
                mergeFronts(parentReported, parentReportedEpochs, front, stats.ruleEpochs)
            }
        }
    }

    val scoreStart = System.nanoTime()
    val scores = when {
        selection != null -> finalScores(rocFront, ff, weights = selection.weights?.takeIf { rocFront === front }, env = env)
        // --cheap-score same: cheap candidates ranked with the full evolutions' score (all rules)
        phase == EvolutionPhase.CHEAP && ff.cheapScore && ff.score != org.jetbrains.bio.qfarm.params.RocScore.COUNT ->
            finalScores(rocFront, ff.copy(mode = org.jetbrains.bio.qfarm.params.FinalFrontMode.ALL), env = env)
        else -> computeFrontScores(rocFront, env)
    }
    org.jetbrains.bio.qfarm.util.Timings.add("$ph.scores", System.nanoTime() - scoreStart)

    return if (selection != null)
        ScoredFront(front, scores, stats, allRules = allRules, allRuleEpochs = run.stats.ruleEpochs, selection = selection)
    else ScoredFront(front, scores, stats)
}

fun cheapTopRange(
    attributes: List<Int>,
    env: EvolutionEnvironment = GLOBAL_ENV,
    // cheap evolutions see the parent's whole front (as before --final-front existed), for seeds and ROC
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.seedFront,
    parentEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.seedEpochs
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
    /** Seeds: all rules of the parent's evolution. */
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.seedFront,
    parentEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.seedEpochs,
    /** Parent's reported rules (ROC comparison). */
    parentReported: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? =
        EvolutionContext.frontStack.lastOrNull()?.front,
    parentReportedEpochs: IntArray? =
        EvolutionContext.frontStack.lastOrNull()?.evolution?.ruleEpochs
): ScoredFront {

    return topRange(
        attributes = attributes,
        parentFront = parentFront,
        parentEpochs = parentEpochs,
        parentReported = parentReported,
        parentReportedEpochs = parentReportedEpochs,
        phase = EvolutionPhase.FULL,
        env = env,
        popSize = hp.popSizeFull,
        generationCount = hp.maxGenFull,
        label = "🏆 FULL SEARCH"
    )
}

package org.jetbrains.bio.qfarm.evolution

import io.jenetics.Genotype
import io.jenetics.engine.Engine
import io.jenetics.Optimize
import io.jenetics.Phenotype
import io.jenetics.engine.EvolutionInit
import io.jenetics.engine.EvolutionResult
import io.jenetics.engine.EvolutionStream
import io.jenetics.ext.moea.Pareto
import io.jenetics.ext.moea.Vec
import io.jenetics.ext.moea.NSGA2Selector
import io.jenetics.util.Factory
import io.jenetics.util.ISeq
import io.jenetics.util.MSeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.GLOBAL_ENV
import org.jetbrains.bio.qfarm.core.PercentileAttributeMutator
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.core.SupportThresholdConstraint
import org.jetbrains.bio.qfarm.core.createGenotypeFactory
import org.jetbrains.bio.qfarm.core.normalizeSeedGenotype
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evaluation.evaluateRule
import org.jetbrains.bio.qfarm.evolution.coverage.AcceptedRule
import org.jetbrains.bio.qfarm.evolution.coverage.CoverageResult
import org.jetbrains.bio.qfarm.evolution.coverage.CoverageTestRecord
import org.jetbrains.bio.qfarm.evolution.coverage.EpochRecord
import org.jetbrains.bio.qfarm.evolution.coverage.EpochsSummary
import org.jetbrains.bio.qfarm.evolution.coverage.PercentileGrid
import org.jetbrains.bio.qfarm.evolution.coverage.bestLowerBoundScores
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.explainedness
import org.jetbrains.bio.qfarm.evolution.coverage.frontFitTest
import org.jetbrains.bio.qfarm.evolution.coverage.frontPredictions
import org.jetbrains.bio.qfarm.evolution.stopping.CrowdingStabilityCriterion
import org.jetbrains.bio.qfarm.evolution.stopping.StopMonitor
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.PURPLE
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.params.multimodalityParams
import org.jetbrains.bio.qfarm.params.stopParams
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import org.jetbrains.bio.qfarm.util.paretoFrontOf
import io.jenetics.util.RandomRegistry
import java.util.SplittableRandom
import java.util.function.Predicate
import java.util.random.RandomGenerator
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

private typealias RulePheno = Phenotype<AttributeGene, Vec<DoubleArray>>

/** Final Pareto front of one evolution and how long it ran. */
class EvolutionRun(
    val front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>,
    val stats: EvolutionStats
)

/** Result of running one engine stream until the stop rule or the generation cap. */
private class EpochOutcome(
    val last: EvolutionResult<AttributeGene, Vec<DoubleArray>>,
    val monitor: StopMonitor,
    val evolveNanos: Long
)

/**
 * Run one NSGA-II evolution of rules on [fixedAttributes] (every rule uses all of them).
 * Genotype = one RuleSideChromosome (LHS). RHS is handled by evaluation as before.
 *
 * `generationCount` is the maximum number of generations; the stop criterion usually ends the evolution
 * earlier (see [StopCriterionParams]).
 *
 * Online epochs run after the first one (see [MultimodalityParams]; CHEAP evolutions at most
 * [MultimodalityParams.cheapMaxEpochs]); the returned front is the union of the accepted rules of all
 * kept epochs, with raw (support, confidence) fitness, and [EvolutionStats.ruleEpochs] tells which
 * epoch found each rule.
 */
fun runEvolution(
    fixedAttributes: List<Int>,
    popSize: Int = hp.popSizeCheap,
    generationCount: Int = hp.maxGenCheap,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? = ISeq.of(),
    env: EvolutionEnvironment = GLOBAL_ENV,
    oracle: CountingKdTreeOracle,
    evolutionSeed: Long,
    phase: EvolutionPhase,
    stop: StopCriterionParams = stopParams,
    multimodality: MultimodalityParams = multimodalityParams,
    /** --cheap-phase scan with seeds: boxes of the candidate's scan, added to the first population after the parent's rules. */
    extraSeeds: List<org.jetbrains.bio.qfarm.evaluation.scan.ScanBox> = emptyList()
): EvolutionRun {

    return RandomRegistry.with(SplittableRandom(evolutionSeed)) {

        val startNanos = System.nanoTime()

        val cfg = RuleInitConfig(
            rightAttrIndex = env.rightAttrIndex,
            bounds = env.bounds,
            percentile = env.percentileProvider,
            fixedAttributes = fixedAttributes
        )

        val genotypeFactory = createGenotypeFactory(cfg)

        // weighted = epochs 2+: fitness = (weighted support, weighted confidence), see CountingKdTreeOracle.setPositiveWeights
        fun buildEngine(weighted: Boolean): Engine<AttributeGene, Vec<DoubleArray>> {
            val fitness: (Genotype<AttributeGene>) -> Vec<DoubleArray> = if (!weighted) {
                { gt -> Vec.of(*evaluateRule(gt, oracle)) }
            } else {
                { gt ->
                    val c = oracle.evaluateWeighted(gt)
                    Vec.of(c.weightedSupport, c.weightedConfidence)
                }
            }
            return Engine
                .builder(fitness, genotypeFactory)
                .optimize(Optimize.MAXIMUM)
                .constraint(
                    SupportThresholdConstraint(
                        genotypeFactory = genotypeFactory,
                        oracle = oracle,
                        rawSupportOnly = weighted
                    )
                )
                .populationSize(popSize)
                .offspringFraction(0.75)
                .alterers(
                    PercentileAttributeMutator(
                        hp.probabilityMutation,
                        cfg.fixedAttributes
                    )
                )
                // no rule is replaced for its age: the Jenetics default (70) threw away long-surviving front rules
                // and put unchecked random rules in their place; within a run no rule can reach generationCount
                .maximalPhenotypeAge(generationCount.toLong())
                .survivorsSelector(NSGA2Selector.ofVec())
                .offspringSelector(NSGA2Selector.ofVec())
                .build()
        }

        val engine = buildEngine(weighted = false)

        val parentSeeds = parentFront?.map {
            normalizeSeedGenotype(
                genotype = it.genotype(),
                cfg = cfg
            )
        }

        // scan boxes: at most a third of the population, evenly spread over the boxes; a box that breaks a gene
        // constraint is left out
        val initGenotypes = if (extraSeeds.isEmpty()) parentSeeds else {
            val fromParent = parentSeeds ?: ISeq.empty()
            val limit = min(popSize / 3, (popSize - fromParent.size()).coerceAtLeast(0))
            val boxes = org.jetbrains.bio.qfarm.evaluation.scan.CheapScan.thinSeeds(extraSeeds, limit)
                .mapNotNull { org.jetbrains.bio.qfarm.evaluation.scan.CheapScan.seedGenotype(it, cfg) }
            fromParent.append(boxes)
        }

        val padded = if (initGenotypes == null) {
            null
        } else {
            val need = (popSize - initGenotypes.size()).coerceAtLeast(0)
            val ms = MSeq.ofLength<Genotype<AttributeGene>>(need)

            for (i in 0 until need) {
                ms[i] = genotypeFactory.newInstance()
            }

            val randomFill: ISeq<Genotype<AttributeGene>> = ms.toISeq()
            initGenotypes.append(randomFill)
        }

        val stream = if (padded != null) {
            val init = EvolutionInit.of(padded, 1)
            engine.stream(init)
        } else {
            engine.stream()
        }

        // every evolution (cheap or full) gets the stop limit of its own population; --evo-*-gen stays the cap
        fun runStream(s: EvolutionStream<AttributeGene, Vec<DoubleArray>>): EpochOutcome {
            val monitor = StopMonitor(CrowdingStabilityCriterion(stop.copy(maxStdDev = stop.limitFor(popSize))))
            // Engine time of every generation, including the one on which the criterion fires
            // (the stream does not emit that one, so it is counted in the predicate).
            var evolveNanos = 0L
            val lastEmitted = s
                .limit(Predicate { result ->
                    evolveNanos += result.durations().evolveDuration().toNanos()
                    !monitor.observe(result)
                })
                .limit(generationCount.toLong())
                .reduce { _, b -> b }
            // the stream does not emit the generation on which the criterion fired, but the monitor has seen it
            val last = monitor.lastResult ?: lastEmitted.orElseThrow()
            return EpochOutcome(last, monitor, evolveNanos)
        }

        val first = runStream(stream)
        val monitor = first.monitor
        val last = first.last
        val firstFront = ISeq.of(paretoFrontOf(last.population()))

        val out = runEpochs(
            mm = if (phase == EvolutionPhase.CHEAP) multimodality.copy(maxEpochs = multimodality.cheapMaxEpochs) else multimodality,
            env = env,
            oracle = oracle,
            cfg = cfg,
            genotypeFactory = genotypeFactory,
            popSize = popSize,
            attributes = fixedAttributes,
            firstFront = firstFront,
            firstLast = last,
            buildEngine = { weighted -> buildEngine(weighted) },
            runStream = { s -> runStream(s) }
        )

        val seconds = (System.nanoTime() - startNanos) / 1e9

        EvolutionRun(
            front = out.front,
            stats = EvolutionStats(
                phase = phase,
                populationSize = popSize,
                maxGenerations = generationCount,
                generations = out.generations,
                seconds = seconds,
                evolveSeconds = (first.evolveNanos + out.evolveNanos) / 1e9,
                stopGeneration = monitor.stopGeneration,
                epochs = out.summary,
                ruleEpochs = out.ruleEpochs
            )
        )
    }
}

private class EpochsOutcome(
    val front: ISeq<RulePheno>,
    val ruleEpochs: IntArray,
    val summary: EpochsSummary,
    val generations: Long,
    val evolveNanos: Long
)

/**
 * The online epochs after epoch 1 (see [MultimodalityParams]). Runs inside the evolution's
 * RandomRegistry scope, so shuffles and seeds use the evolution's own random generator.
 */
private fun runEpochs(
    mm: MultimodalityParams,
    env: EvolutionEnvironment,
    oracle: CountingKdTreeOracle,
    cfg: RuleInitConfig,
    genotypeFactory: Factory<Genotype<AttributeGene>>,
    popSize: Int,
    attributes: List<Int>,
    firstFront: ISeq<RulePheno>,
    firstLast: EvolutionResult<AttributeGene, Vec<DoubleArray>>,
    buildEngine: (Boolean) -> Engine<AttributeGene, Vec<DoubleArray>>,
    runStream: (EvolutionStream<AttributeGene, Vec<DoubleArray>>) -> EpochOutcome
): EpochsOutcome {
    val data = env.datasetWithHeader.data
    val labels = env.datasetWithHeader.labels
    val rows = data.size
    val base = labels.count { it == 1 }.toDouble() / rows
    val z = mm.wilsonZ
    val random = RandomRegistry.random()

    fun acceptedRule(pt: RulePheno, epoch: Int): AcceptedRule {
        val mask = coveredRows(pt.genotype(), data)
        var pos = 0
        var r = mask.nextSetBit(0)
        while (r >= 0) { if (labels[r] == 1) pos++; r = mask.nextSetBit(r + 1) }
        return AcceptedRule(mask, mask.cardinality(), pos, epoch)
    }

    val accepted = ArrayList<AcceptedRule>()
    val phenos = ArrayList<RulePheno>()
    val seen = HashSet<Genotype<AttributeGene>>()
    for (pt in firstFront) {
        accepted += acceptedRule(pt, 1)
        phenos += pt
        seen += pt.genotype()
    }
    val records = ArrayList<EpochRecord>()
    records += EpochRecord(1, true)
    val tests = ArrayList<CoverageTestRecord>()

    // nodes with more than mm.maxDimensions attributes are not tested (the grid gets too coarse)
    val grid = if (attributes.size > mm.maxDimensions) null
        else PercentileGrid(data, attributes, env.sortedColumns, PercentileGrid.bins(rows, attributes.size, mm.rowsPerCell, mm.minBins, mm.maxBins))

    var population = firstLast.population()
    var generation = firstLast.generation()
    var extraEvolveNanos = 0L
    var aucNow = AUC.compute(labels, bestLowerBoundScores(accepted, rows, z))
    var epoch = 1

    try {
        while (true) {
            val explained = explainedness(accepted, rows, base, z)
            val result = if (grid == null) {
                CoverageResult(false, 1.0, 0.0, 0.0, null, skipped = "more than ${mm.maxDimensions} attributes")
            } else {
                frontFitTest(grid, labels, frontPredictions(accepted, rows, base), base, z, mm.shuffles, random)
            }
            tests += CoverageTestRecord(epoch, result)
            println(
                "$PURPLE [epochs] ${epochLabel(env, attributes)} coverage test after epoch $epoch: " +
                    (result.skipped?.let { "skipped ($it)" }
                        ?: "${if (result.go) "another epoch" else "done"} (p=${"%.2f".format(result.pValue)}, " +
                            "excess ${"%.1f".format(result.observed)} vs null max ${"%.1f".format(result.nullMax)})") + RESET
            )
            if (!result.go || epoch >= mm.maxEpochs) break

            epoch++
            val weights = DoubleArray(rows) { r -> if (labels[r] == 1) (1.0 - explained[r]).pow(mm.weightPower) else 1.0 }
            oracle.setPositiveWeights(weights)

            // same population, worst part replaced by rules inside the region the test found
            val genotypes = ArrayList(population.map { it.genotype() }.asList())
            val nSeeds = min(genotypes.size, (mm.seedFraction * popSize).roundToInt())
            if (nSeeds > 0 && result.box != null) {
                val ranks = Pareto.rank(ISeq.of(population.map { it.fitness() }.asList())) { a, b -> a.dominance(b) }
                val worst = genotypes.indices.sortedByDescending { ranks[it] }.take(nSeeds)
                for (i in worst) genotypes[i] = seedGenotype(result.box, cfg, genotypeFactory, random)
            }
            val outcome = runStream(buildEngine(true).stream(EvolutionInit.of(ISeq.of(genotypes), generation + 1)))
            extraEvolveNanos += outcome.evolveNanos
            val epochGenerations = outcome.last.generation() - generation
            population = outcome.last.population()
            generation = outcome.last.generation()

            // the epoch's front under weighted fitness, re-evaluated with raw counts
            val epochFront = paretoFrontOf(outcome.last.population())
            val newRules = ArrayList<AcceptedRule>()
            val newPhenos = ArrayList<RulePheno>()
            for (pt in epochFront) {
                if (pt.genotype() in seen) continue
                val rule = acceptedRule(pt, epoch)
                if (rule.support == 0 || rule.lowerBound(z) <= base) continue
                val raw = oracle.evaluate(pt.genotype())
                newRules += rule
                newPhenos += Phenotype.of(pt.genotype(), pt.generation(), Vec.of(raw.support.toDouble(), raw.confidence))
            }
            val aucAfter = if (newRules.isEmpty()) aucNow
            else AUC.compute(labels, bestLowerBoundScores(accepted + newRules, rows, z))
            val gain = aucAfter - aucNow
            val kept = newRules.isNotEmpty() && gain >= mm.minAucGain
            records += EpochRecord(epoch, kept)
            println(
                "$PURPLE [epochs] ${epochLabel(env, attributes)} epoch $epoch: $epochGenerations generations, " +
                    "${newRules.size} new rules accepted, AUC gain ${"%.4f".format(gain)} -> ${if (kept) "kept" else "dropped"}$RESET"
            )
            if (!kept) break                       // nothing would change the weights any more
            accepted += newRules
            phenos += newPhenos
            newPhenos.forEach { seen += it.genotype() }
            aucNow = aucAfter
        }
    } finally {
        oracle.setPositiveWeights(null)
    }

    return EpochsOutcome(
        front = ISeq.of(phenos),
        ruleEpochs = IntArray(accepted.size) { accepted[it].epoch },
        summary = EpochsSummary(records, tests, mm.maxEpochs),
        generations = generation,
        evolveNanos = extraEvolveNanos
    )
}

/** A rule inside a box of percentiles (one (low, high) pair per attribute of cfg.fixedAttributes). */
private fun seedGenotype(
    box: List<Pair<Double, Double>>,
    cfg: RuleInitConfig,
    genotypeFactory: Factory<Genotype<AttributeGene>>,
    random: RandomGenerator
): Genotype<AttributeGene> {
    val genes = ArrayList<AttributeGene>(cfg.fixedAttributes.size)
    for ((j, idx) in cfg.fixedAttributes.withIndex()) {
        val (lo, hi) = box[j]
        val maxW = min(hp.maxWidth, 1.0)
        val width = min(maxW, 0.05 + random.nextDouble() * max(0.01, hi - lo - 0.05))
        val centre = lo + random.nextDouble() * (hi - lo)
        val pL = (centre - width / 2).coerceIn(0.0, 1.0 - width)
        val pR = pL + width
        val gene = AttributeGene(
            attributeIndex = idx,
            lowerBound = cfg.percentile.value(idx, pL).coerceAtLeast(cfg.bounds[idx][0]),
            upperBound = cfg.percentile.value(idx, pR).coerceAtMost(cfg.bounds[idx][1]),
            min = cfg.bounds[idx][0],
            max = cfg.bounds[idx][1],
            pLeft = pL,
            pRight = pR,
            cfg = cfg
        )
        if (!gene.isValid()) return genotypeFactory.newInstance()
        genes += gene
    }
    val chromosome = RuleSideChromosome(ISeq.of(genes), cfg)
    return if (chromosome.isValid()) Genotype.of(chromosome) else genotypeFactory.newInstance()
}

private fun epochLabel(env: EvolutionEnvironment, attributes: List<Int>): String =
    attributes.joinToString(" AND ", "[", "]") { env.columnNames.getOrNull(it) ?: "attr#$it" }

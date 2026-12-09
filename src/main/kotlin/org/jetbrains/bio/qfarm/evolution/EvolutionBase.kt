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
import org.jetbrains.bio.qfarm.core.createIndexPool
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
import org.jetbrains.bio.qfarm.evolution.coverage.coverageTest
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.explainedness
import org.jetbrains.bio.qfarm.evolution.coverage.frontFitTest
import org.jetbrains.bio.qfarm.evolution.coverage.frontPredictions
import org.jetbrains.bio.qfarm.params.CoverageTestKind
import org.jetbrains.bio.qfarm.params.HighDimTest
import org.jetbrains.bio.qfarm.evolution.stopping.CrowdingStabilityCriterion
import org.jetbrains.bio.qfarm.evolution.stopping.StopMonitor
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.PURPLE
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.StopMode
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
    val monitor: StopMonitor?,
    val evolveNanos: Long
)

/**
 * Run one NSGA-II evolution using only `searchAttributes` as LHS candidates.
 * Genotype = one RuleSideChromosome (LHS). RHS is handled by evaluation as before.
 *
 * `generationCount` is the maximum number of generations; with
 * `stop.mode == STOP` the evolution can end earlier (see [StopCriterionParams]).
 *
 * FULL evolutions with [MultimodalityParams.mode] other than OFF run online epochs after the first
 * one (see [MultimodalityParams]); the returned front is then the union of the accepted rules of all
 * kept epochs, with raw (support, confidence) fitness, and [EvolutionStats.ruleEpochs] tells which
 * epoch found each rule. With OFF, and for CHEAP evolutions, nothing changes.
 */
fun runEvolution(
    fixedAttributes: List<Int>,
    searchAttributes: List<Int> = listOf(),
    popSize: Int = hp.popSizeCheap,
    generationCount: Int = hp.maxGenCheap,
    parentFront: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>? = ISeq.of(),
    env: EvolutionEnvironment = GLOBAL_ENV,
    oracle: CountingKdTreeOracle,
    evolutionSeed: Long,
    phase: EvolutionPhase,
    stop: StopCriterionParams = stopParams,
    multimodality: MultimodalityParams = multimodalityParams,
    dedupe: org.jetbrains.bio.qfarm.params.DedupeParams = org.jetbrains.bio.qfarm.params.dedupeParams
): EvolutionRun {

    return RandomRegistry.with(SplittableRandom(evolutionSeed)) {

        val startNanos = System.nanoTime()

        val cfg = RuleInitConfig(
            rightAttrIndex = env.rightAttrIndex,
            bounds = env.bounds,
            percentile = env.percentileProvider,
            fixedAttributes = fixedAttributes,
            searchAttributes = searchAttributes
        )

        val indexPool = createIndexPool(cfg)
        val genotypeFactory = createGenotypeFactory(cfg, indexPool)

        // --dedupe-when generation (full evolutions only): duplicates of every start population are replaced
        val deduper = if (phase == EvolutionPhase.FULL && dedupe.perGeneration) {
            val repairRaw = SupportThresholdConstraint(genotypeFactory = genotypeFactory, oracle = oracle, rawSupportOnly = true)
            org.jetbrains.bio.qfarm.evolution.dedupe.PopulationDeduper(dedupe, env, genotypeFactory, cfg.fixedAttributes) { ph, gen ->
                if (repairRaw.test(ph)) ph else Phenotype.of(repairRaw.repair(ph, gen).genotype(), gen)
            }
        } else null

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
                .survivorsSelector(NSGA2Selector.ofVec())
                .offspringSelector(NSGA2Selector.ofVec())
                .let { b -> if (deduper != null) b.interceptor(io.jenetics.engine.EvolutionInterceptor.ofBefore { st -> deduper.clean(st) }) else b }
                .build()
        }

        val engine = buildEngine(weighted = false)

        val initGenotypes = parentFront?.map {
            normalizeSeedGenotype(
                genotype = it.genotype(),
                cfg = cfg,
                indexPool = indexPool
            )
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

        fun runStream(
            s: EvolutionStream<AttributeGene, Vec<DoubleArray>>,
            seeded: Boolean,
            stopMode: StopMode
        ): EpochOutcome {
            val monitor = if (stopMode == StopMode.OFF) {
                null
            } else {
                StopMonitor(
                    // each evolution (cheap or full) gets the limit of its own population
                    criterion = CrowdingStabilityCriterion(stop.copy(maxStdDev = stop.limitFor(popSize))),
                    env = env,
                    phase = phase,
                    attributes = fixedAttributes + searchAttributes,
                    populationSize = popSize,
                    maxGenerations = generationCount,
                    seeded = seeded,
                    aucEvery = stop.aucEveryGenerations,
                    keepStopFront = stopMode == StopMode.LOG_ONLY
                )
            }

            // Engine time of every generation, including the one on which STOP fires
            // (the stream does not emit that one, so it is counted in the predicate).
            var evolveNanos = 0L
            val stopping = monitor != null && stopMode == StopMode.STOP

            val ph = phase.name
            val stoppable = if (stopping) {
                s.limit(Predicate { result ->
                    evolveNanos += result.durations().evolveDuration().toNanos()
                    org.jetbrains.bio.qfarm.util.Timings.time("$ph.stop_monitor") { !monitor!!.observe(result) }
                })
            } else {
                s
            }

            val lastEmitted = stoppable
                .limit(generationCount.toLong())
                .peek { result ->
                    if (!stopping) evolveNanos += result.durations().evolveDuration().toNanos()
                    if (monitor != null && stopMode == StopMode.LOG_ONLY) {
                        org.jetbrains.bio.qfarm.util.Timings.time("${phase.name}.stop_monitor") { monitor.observe(result) }
                    }
                }
                .reduce { _, b -> b }

            // In STOP mode the stream does not emit the generation on which the
            // criterion fired, but the monitor has seen it: use that one.
            val last = monitor?.lastResult ?: lastEmitted.orElseThrow()
            return EpochOutcome(last, monitor, evolveNanos)
        }

        val firstStart = System.nanoTime()
        val first = runStream(stream, seeded = parentFront != null && !parentFront.isEmpty, stopMode = stop.mode)
        org.jetbrains.bio.qfarm.util.Timings.add("${phase.name}.epoch1.stream_wall", System.nanoTime() - firstStart)
        org.jetbrains.bio.qfarm.util.Timings.add("${phase.name}.epoch1.engine", first.evolveNanos)
        val monitor = first.monitor
        val last = first.last
        var front = ISeq.of(paretoFrontOf(last.population()))

        // Wall time of the evolution itself: analysis-only work of the monitor is left out,
        // and the per-generation AUC is computed in finish(), after the time is taken.
        val firstSeconds = (System.nanoTime() - startNanos - (monitor?.analysisNanos ?: 0L)) / 1e9
        monitor?.finish(stop.mode, seconds = firstSeconds, engineSeconds = first.evolveNanos / 1e9)

        var generations = last.generation()
        var evolveNanos = first.evolveNanos
        var summary: EpochsSummary? = null
        var ruleEpochs: IntArray? = null

        val epochsHere = multimodality.mode != MultimodalityMode.OFF &&
                (phase == EvolutionPhase.FULL || (phase == EvolutionPhase.CHEAP && multimodality.cheap))
        if (epochsHere) {
            // later epochs end by the stop rule in STOP mode, otherwise at the generation cap
            val laterMode = if (stop.mode == StopMode.STOP) StopMode.STOP else StopMode.OFF
            val epochsStart = System.nanoTime()
            val out = runEpochs(
                ph = phase.name,
                mm = if (phase == EvolutionPhase.CHEAP) multimodality.copy(maxEpochs = multimodality.cheapMaxEpochs) else multimodality,
                env = env,
                oracle = oracle,
                cfg = cfg,
                indexPool = indexPool,
                genotypeFactory = genotypeFactory,
                popSize = popSize,
                attributes = fixedAttributes + searchAttributes,
                firstFront = front,
                parentFront = parentFront,
                firstLast = last,
                firstStopGeneration = monitor?.stopGeneration,
                buildEngine = { weighted -> buildEngine(weighted) },
                runStream = { s -> runStream(s, seeded = true, stopMode = laterMode) }
            )
            org.jetbrains.bio.qfarm.util.Timings.add("${phase.name}.epochs.total_wall", System.nanoTime() - epochsStart)
            org.jetbrains.bio.qfarm.util.Timings.add("${phase.name}.epochs.later_engine", out.evolveNanos)
            front = out.front
            ruleEpochs = out.ruleEpochs
            summary = out.summary
            generations = out.generations
            evolveNanos += out.evolveNanos
        }

        val seconds = (System.nanoTime() - startNanos - (monitor?.analysisNanos ?: 0L)) / 1e9
        if (deduper != null) org.jetbrains.bio.qfarm.util.Timings.add("${phase.name}.dedupe.generation", deduper.nanos)

        EvolutionRun(
            front = front,
            stats = EvolutionStats(
                phase = phase,
                populationSize = popSize,
                maxGenerations = generationCount,
                generations = generations,
                seconds = seconds,
                evolveSeconds = evolveNanos / 1e9,
                stopMode = stop.mode,
                stopGeneration = monitor?.stopGeneration,
                stopFront = monitor?.stopFront,
                epochs = summary,
                ruleEpochs = ruleEpochs,
                dedupeReplaced = deduper?.replaced ?: 0L,
                dedupeSeconds = (deduper?.nanos ?: 0L) / 1e9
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
    ph: String,
    mm: MultimodalityParams,
    env: EvolutionEnvironment,
    oracle: CountingKdTreeOracle,
    cfg: RuleInitConfig,
    indexPool: IndexPool,
    genotypeFactory: Factory<Genotype<AttributeGene>>,
    popSize: Int,
    attributes: List<Int>,
    firstFront: ISeq<RulePheno>,
    parentFront: ISeq<RulePheno>?,
    firstLast: EvolutionResult<AttributeGene, Vec<DoubleArray>>,
    firstStopGeneration: Long?,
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
    org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.accept_epoch1") {
        for (pt in firstFront) {
            accepted += acceptedRule(pt, 1)
            phenos += pt
            seen += pt.genotype()
        }
    }
    val records = ArrayList<EpochRecord>()
    records += EpochRecord(1, firstLast.generation(), firstStopGeneration, firstFront.size(), firstFront.size(), true, null)
    val tests = ArrayList<CoverageTestRecord>()

    val space = org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.grid") { testSpace(mm, env, attributes, parentFront, acceptedRule = { acceptedRule(it, 0) }, base = base) }
    val grid = space?.grid

    var population = firstLast.population()
    var generation = firstLast.generation()
    var extraEvolveNanos = 0L
    var aucNow = org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.gate_auc") { AUC.compute(labels, bestLowerBoundScores(accepted, rows, z)) }
    var epoch = 1

    try {
        while (true) {
            val explained = org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.explainedness") { explainedness(accepted, rows, base, z) }
            val testStart = System.nanoTime()
            val result = if (grid == null || space == null) {
                CoverageResult(false, 1.0, 0.0, 0.0, 0, 0, null, skipped = "more than ${mm.maxDimensions} attributes")
            } else {
                val raw = when (mm.coverageTest) {
                    CoverageTestKind.LEVEL_SETS -> coverageTest(grid, labels, explained, mm.explainedThreshold, z, mm.shuffles, random)
                    CoverageTestKind.FRONT_FIT -> frontFitTest(grid, labels, frontPredictions(accepted, rows, base), base, z, mm.shuffles, random,
                        smooth = space.name != "coarse grid")
                }
                // in the projected space the box must come back to the node's attributes: take it from the region's rows
                val box = if (space.name == "projected" && raw.go && raw.regionCells != null) boxFromRows(grid, raw.regionCells, data, attributes, env.sortedColumns) else raw.box
                raw.copy(box = box, space = space.name, bins = grid.k)
            }
            if (result.skipped == null) org.jetbrains.bio.qfarm.util.Timings.add("$ph.epochs.coverage_test", System.nanoTime() - testStart)
            tests += CoverageTestRecord(epoch, result)
            println(
                "$PURPLE [epochs] ${epochLabel(env, attributes)} coverage test after epoch $epoch: " +
                    (result.skipped?.let { "skipped ($it)" }
                        ?: "${if (result.go) "another epoch" else "done"} (p=${"%.2f".format(result.pValue)}, " +
                            "excess ${"%.1f".format(result.observed)} vs null max ${"%.1f".format(result.nullMax)})") + RESET
            )
            if (mm.mode == MultimodalityMode.LOG_ONLY || !result.go || epoch >= mm.maxEpochs) break

            epoch++
            val seedStart = System.nanoTime()
            val weights = DoubleArray(rows) { r -> if (labels[r] == 1) (1.0 - explained[r]).pow(mm.weightPower) else 1.0 }
            oracle.setPositiveWeights(weights)

            // same population, worst part replaced by rules inside the region the test found
            val genotypes = ArrayList(population.map { it.genotype() }.asList())
            val nSeeds = min(genotypes.size, (mm.seedFraction * popSize).roundToInt())
            if (nSeeds > 0 && result.box != null) {
                val ranks = Pareto.rank(ISeq.of(population.map { it.fitness() }.asList())) { a, b -> a.dominance(b) }
                val worst = genotypes.indices.sortedByDescending { ranks[it] }.take(nSeeds)
                for (i in worst) genotypes[i] = seedGenotype(result.box, cfg, indexPool, genotypeFactory, random)
            }
            org.jetbrains.bio.qfarm.util.Timings.add("$ph.epochs.reweight_seed", System.nanoTime() - seedStart)
            val outcome = org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.later_stream_wall") { runStream(buildEngine(true).stream(EvolutionInit.of(ISeq.of(genotypes), generation + 1))) }
            extraEvolveNanos += outcome.evolveNanos
            val epochGenerations = outcome.last.generation() - generation
            population = outcome.last.population()
            generation = outcome.last.generation()

            // the epoch's front under weighted fitness, re-evaluated with raw counts
            val acceptStart = System.nanoTime()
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
            org.jetbrains.bio.qfarm.util.Timings.add("$ph.epochs.accept_new", System.nanoTime() - acceptStart)
            val aucAfter = if (newRules.isEmpty()) aucNow
            else org.jetbrains.bio.qfarm.util.Timings.time("$ph.epochs.gate_auc") { AUC.compute(labels, bestLowerBoundScores(accepted + newRules, rows, z)) }
            val gain = aucAfter - aucNow
            val kept = newRules.isNotEmpty() && gain >= mm.minAucGain
            records += EpochRecord(epoch, epochGenerations, outcome.monitor?.stopGeneration, epochFront.size(), newRules.size, kept, gain)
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
        summary = EpochsSummary(mm.mode, records, tests, aucNow, mm.maxEpochs),
        generations = generation,
        evolveNanos = extraEvolveNanos
    )
}

/** A rule inside a box of percentiles (one (low, high) pair per attribute of cfg.fixedAttributes). */
private fun seedGenotype(
    box: List<Pair<Double, Double>>,
    cfg: RuleInitConfig,
    indexPool: IndexPool,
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
    val chromosome = RuleSideChromosome(ISeq.of(genes), cfg, indexPool)
    return if (chromosome.isValid()) Genotype.of(chromosome) else genotypeFactory.newInstance()
}

private fun epochLabel(env: EvolutionEnvironment, attributes: List<Int>): String =
    attributes.joinToString(" AND ", "[", "]") { env.columnNames.getOrNull(it) ?: "attr#$it" }

/** The space the coverage test runs in for a node (null = no test). */
private class TestSpace(val name: String, val grid: PercentileGrid)

private fun testSpace(
    mm: MultimodalityParams,
    env: EvolutionEnvironment,
    attributes: List<Int>,
    parentFront: ISeq<RulePheno>?,
    acceptedRule: (RulePheno) -> AcceptedRule,
    base: Double
): TestSpace? {
    val data = env.datasetWithHeader.data
    val rows = data.size
    val d = attributes.size
    fun normal() = TestSpace("grid", PercentileGrid(data, attributes, env.sortedColumns, PercentileGrid.bins(rows, d, mm.rowsPerCell, mm.minBins, mm.maxBins)))
    if (d <= 2) return normal()
    return when (mm.highDimTest) {
        HighDimTest.SKIP -> if (d <= mm.maxDimensions) normal() else null
        HighDimTest.COARSE -> TestSpace("coarse grid", PercentileGrid(data, attributes, env.sortedColumns,
            PercentileGrid.bins(rows, d, mm.coarseRowsPerCell, mm.coarseMinBins, mm.maxBins)))
        HighDimTest.PROJECTED -> {
            if (parentFront == null || parentFront.isEmpty) {
                if (d <= mm.maxDimensions) normal() else null
            } else {
                val newAttr = attributes.last()
                val parentPrediction = frontPredictions(parentFront.map { acceptedRule(it) }.asList(), rows, base)
                val column = DoubleArray(rows) { data[it][newAttr] }
                TestSpace("projected", PercentileGrid.fromColumns(listOf(column, parentPrediction),
                    PercentileGrid.bins(rows, 2, mm.rowsPerCell, mm.minBins, mm.maxBins)))
            }
        }
    }
}

/**
 * Seed box of a region given by its cells: per node attribute, the 5% to 95% range of the rows' percentile
 * positions (at least 0.05 wide).
 */
private fun boxFromRows(grid: PercentileGrid, cells: IntArray, data: List<DoubleArray>, attributes: List<Int>, sorted: List<DoubleArray>): List<Pair<Double, Double>> {
    val inRegion = BooleanArray(grid.cells).also { b -> cells.forEach { b[it] = true } }
    val rowsIn = (data.indices).filter { inRegion[grid.cellOfRow[it]] }
    return attributes.map { a ->
        if (rowsIn.isEmpty()) 0.0 to 1.0 else {
            val p = rowsIn.map { PercentileGrid.percentileOf(sorted[a], data[it][a]) }.sorted()
            var lo = p[(0.05 * (p.size - 1)).toInt()]; var hi = p[(0.95 * (p.size - 1)).toInt()]
            if (hi - lo < 0.05) { val c = (lo + hi) / 2; lo = (c - 0.025).coerceAtLeast(0.0); hi = (lo + 0.05).coerceAtMost(1.0) }
            lo to hi
        }
    }
}

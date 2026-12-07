package org.jetbrains.bio.qfarm.evolution.coverage

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evaluation.CountingKdTreeOracle
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.EvolutionRun
import org.jetbrains.bio.qfarm.evolution.SortedColumnsPercentileProvider
import org.jetbrains.bio.qfarm.evolution.runEvolution
import org.jetbrains.bio.qfarm.params.CoverageTestKind
import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.StopCriterionParams
import org.jetbrains.bio.qfarm.params.StopMode
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.computeBoundsFromSorted
import org.jetbrains.bio.qfarm.util.computeSortedColumns
import org.jetbrains.bio.qfarm.util.detectDiscreteColumns
import org.jetbrains.bio.qfarm.util.combinedParetoFront
import org.jetbrains.bio.qfarm.util.mergeFronts
import org.jetbrains.bio.qfarm.util.paretoFrontOf
import org.jetbrains.bio.qfarm.evolution.ScoredFront
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One attribute with positives at both ends (like X2 of Friedman #1): a single NSGA-II front keeps one
 * end; the online epochs must add the other.
 */
class EpochsTest {

    private val env: EvolutionEnvironment = run {
        val r = Random(7)
        val n = 3000
        val data = List(n) { doubleArrayOf(r.nextDouble(), r.nextDouble(), 0.0) }
        val labels = IntArray(n) { i ->
            val x = data[i][0]
            val p = if (x < 0.2 || x > 0.8) 0.5 else 0.08
            if (r.nextDouble() < p) 1 else 0
        }
        val ds = DatasetWithHeader(listOf("x", "noise", "y"), data, labels)
        val sorted = computeSortedColumns(data)
        EvolutionEnvironment(ds, ds.header, sorted, computeBoundsFromSorted(sorted), SortedColumnsPercentileProvider(sorted),
            detectDiscreteColumns(sorted), rightAttrIndex = 2)
    }

    private fun evolve(mode: MultimodalityMode, seed: Long = 11, test: CoverageTestKind = CoverageTestKind.LEVEL_SETS): EvolutionRun {
        val oracle = CountingKdTreeOracle.fromDataset(env.datasetWithHeader, listOf(0), env.bounds, env.discreteInfo, leafSize = 32)
        return oracle.use {
            runEvolution(
                fixedAttributes = listOf(0), popSize = 150, generationCount = 300, parentFront = null, env = env,
                oracle = it, evolutionSeed = seed, phase = EvolutionPhase.FULL,
                stop = StopCriterionParams(mode = StopMode.STOP),
                multimodality = MultimodalityParams(mode = mode, coverageTest = test)
            )
        }
    }

    private fun interval(pt: Phenotype<AttributeGene, Vec<DoubleArray>>): Pair<Double, Double> {
        val g = (pt.genotype()[0] as RuleSideChromosome)[0]
        return g.pLeft to g.pRight
    }

    /** A rule mostly inside one end with confidence clearly above the base rate. */
    private fun coversEnd(front: ISeq<Phenotype<AttributeGene, Vec<DoubleArray>>>, low: Boolean): Boolean =
        front.any { pt ->
            val (l, r) = interval(pt)
            val conf = pt.fitness().data()[1]
            conf > 0.35 && if (low) r <= 0.3 else l >= 0.7
        }

    @Test
    fun `OFF runs one epoch and reports no epochs`() {
        val run = evolve(MultimodalityMode.OFF)
        assertNull(run.stats.epochs)
        assertNull(run.stats.ruleEpochs)
    }

    @Test
    fun `LOG_ONLY records one coverage test and adds no epoch`() {
        val log = evolve(MultimodalityMode.LOG_ONLY)
        val s = assertNotNull(log.stats.epochs)
        assertEquals(1, s.epochsRun)
        assertEquals(1, s.tests.size)
        assertTrue(assertNotNull(log.stats.ruleEpochs).all { it == 1 })
        assertEquals(log.front.size(), log.stats.ruleEpochs!!.size)
    }

    @Test
    fun `EPOCHS adds the end that the first front misses`() {
        val run = evolve(MultimodalityMode.EPOCHS)
        val s = assertNotNull(run.stats.epochs)
        val epochs = assertNotNull(run.stats.ruleEpochs)
        assertEquals(run.front.size(), epochs.size)
        assertTrue(s.tests.first().result.go, "the test after epoch 1 should find the other end: ${s.tests.first()}")
        assertTrue(s.epochsKept >= 2, "an extra epoch should be kept: ${s.epochs}")
        assertTrue(coversEnd(run.front, low = true) && coversEnd(run.front, low = false), "both ends should be covered")
        // fitness of the reported rules is raw: support is a row count
        for (pt in run.front) assertEquals(Math.rint(pt.fitness().data()[0]), pt.fitness().data()[0])
        assertTrue(run.stats.generations > 0)
    }

    @Test
    fun `EPOCHS with the front-fit test also adds the missing end`() {
        val run = evolve(MultimodalityMode.EPOCHS, test = CoverageTestKind.FRONT_FIT)
        val s = assertNotNull(run.stats.epochs)
        assertTrue(s.tests.first().result.go, "front-fit test after epoch 1 should find the other end: ${s.tests.first()}")
        assertTrue(s.epochsKept >= 2, "an extra epoch should be kept: ${s.epochs}")
        assertTrue(coversEnd(run.front, low = true) && coversEnd(run.front, low = false), "both ends should be covered")
    }

    @Test
    fun `merging with a parent keeps the later-epoch rules of both fronts`() {
        val parent = evolve(MultimodalityMode.EPOCHS)
        val epochs = assertNotNull(parent.stats.ruleEpochs)
        val later = parent.front.asList().filterIndexed { i, _ -> epochs[i] > 1 }
        assertTrue(later.isNotEmpty(), "the parent should have kept an extra epoch")
        val child = evolve(MultimodalityMode.EPOCHS, seed = 12)
        val childEpochs = assertNotNull(child.stats.ruleEpochs)
        val childLater = child.front.asList().filterIndexed { i, _ -> childEpochs[i] > 1 }

        val merged = mergeFronts(parent.front, epochs, child.front, childEpochs).asList()
        for (pt in later + childLater) assertTrue(merged.any { it === pt }, "a later-epoch rule was dropped")
        // the epoch-1 rules are merged exactly as before
        val firstParent = parent.front.asList().filterIndexed { i, _ -> epochs[i] == 1 }
        val firstChild = child.front.asList().filterIndexed { i, _ -> childEpochs[i] == 1 }
        assertEquals(paretoFrontOf(ISeq.of(firstParent + firstChild)).size() + later.size + childLater.size, merged.size)

        // node labels use the same merge
        val label = combinedParetoFront(ScoredFront(parent.front, doubleArrayOf(), parent.stats), ScoredFront(child.front, doubleArrayOf(), child.stats))
        assertEquals(merged.size, label.size())

        // without epochs the result is the plain Pareto front of the union (behaviour of one-epoch runs)
        assertEquals(paretoFrontOf(parent.front.append(child.front)).size(), mergeFronts(parent.front, null, child.front, null).size())
    }
}

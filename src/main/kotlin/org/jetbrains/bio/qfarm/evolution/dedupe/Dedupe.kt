package org.jetbrains.bio.qfarm.evolution.dedupe

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.engine.EvolutionStart
import io.jenetics.ext.moea.Vec
import io.jenetics.util.Factory
import io.jenetics.util.ISeq
import io.jenetics.util.RandomRegistry
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.wilsonLower
import org.jetbrains.bio.qfarm.params.DedupeKey
import org.jetbrains.bio.qfarm.params.DedupeParams
import org.jetbrains.bio.qfarm.params.DedupeReplace
import org.jetbrains.bio.qfarm.params.hp
import java.util.IdentityHashMap
import kotlin.math.round

/*
 * Duplicate rules (--dedupe). Two places: the final front of a full evolution (dedupeFront) and the start population
 * of every generation (PopulationDeduper, a Jenetics interceptor; duplicates are replaced so the population size stays).
 */

private typealias Pheno = Phenotype<AttributeGene, Vec<DoubleArray>>

private fun genes(gt: Genotype<AttributeGene>): List<AttributeGene> {
    val lhs = gt[0] as RuleSideChromosome
    return (0 until lhs.length()).map { lhs[it] }.filter { !it.isDefault }.sortedBy { it.attributeIndex }
}

/** Key of the exact bound-based kinds: attribute and bounds of every condition. */
internal fun boundsKey(gt: Genotype<AttributeGene>, key: DedupeKey, step: Double): List<Double> {
    val out = ArrayList<Double>()
    for (g in genes(gt)) {
        out += g.attributeIndex.toDouble()
        when (key) {
            DedupeKey.BOUNDS -> { out += g.lowerBound; out += g.upperBound }
            DedupeKey.PERCENTILES -> { out += g.pLeft; out += g.pRight }
            DedupeKey.ROUNDED -> { out += round(g.pLeft / step); out += round(g.pRight / step) }
            else -> error("not a bounds key: $key")
        }
    }
    return out
}

/** Covered rows as 64-bit words, with their count. */
class Rows(val words: LongArray, val count: Int) {
    override fun equals(other: Any?) = other is Rows && words.contentEquals(other.words)
    override fun hashCode() = words.contentHashCode()

    fun jaccard(o: Rows): Double {
        if (count == 0 && o.count == 0) return 1.0
        var inter = 0
        val n = minOf(words.size, o.words.size)
        for (i in 0 until n) inter += java.lang.Long.bitCount(words[i] and o.words[i])
        return inter.toDouble() / (count + o.count - inter)
    }

    companion object {
        fun of(gt: Genotype<AttributeGene>, env: EvolutionEnvironment): Rows {
            val b = coveredRows(gt, env.datasetWithHeader.data)
            val w = b.toLongArray()
            return Rows(w.copyOf(maxOf(w.size, (env.datasetWithHeader.data.size + 63) / 64)), b.cardinality())
        }
    }
}

private fun lb(p: Pheno): Double {
    if (!p.isEvaluated) return -1.0
    val f = p.fitness().data()
    return wilsonLower(f[0] * f[1], f[0], 1.645)
}

/** Greedy near-duplicate filter: [order] = preference; returns the kept positions (in preference order). */
internal fun nearKeep(order: List<Int>, rows: (Int) -> Rows, threshold: Double): List<Int> {
    val kept = ArrayList<Int>()
    val keptRows = ArrayList<Rows>()
    for (i in order) {
        val r = rows(i)
        var dup = false
        for (k in keptRows) {
            // Jaccard >= t needs min/max support >= t: skip pairs that cannot reach it
            val lo = minOf(r.count, k.count); val hi = maxOf(r.count, k.count)
            if (hi > 0 && lo.toDouble() / hi < threshold) continue
            if (r.jaccard(k) >= threshold) { dup = true; break }
        }
        if (!dup) { kept += i; keptRows += r }
    }
    return kept
}

/**
 * Positions of the rules of [front] that are kept (in front order). Among duplicates the kept rule is the one of
 * the earliest epoch, then with the fewest conditions, then with the best Wilson lower bound, then the larger support.
 */
fun dedupeFront(front: ISeq<Pheno>, epochs: IntArray?, p: DedupeParams, env: EvolutionEnvironment): IntArray {
    val n = front.size()
    val key = p.key
    if (key == null || key == DedupeKey.OFF || n == 0) return IntArray(n) { it }
    val ep = epochs?.takeIf { it.size == n } ?: IntArray(n) { 1 }
    val cond = IntArray(n) { genes(front[it].genotype()).size }
    val order = (0 until n).sortedWith(compareBy<Int>({ ep[it] }, { cond[it] }, { -lb(front[it]) },
        { -(if (front[it].isEvaluated) front[it].fitness().data()[0] else 0.0) }, { it }))
    val kept: List<Int> = when (key) {
        DedupeKey.NEAR -> {
            val rows = HashMap<Int, Rows>()
            nearKeep(order, { rows.getOrPut(it) { Rows.of(front[it].genotype(), env) } }, p.jaccard)
        }
        else -> {
            val seen = HashSet<Any>()
            order.filter { seen.add(exactKey(front[it], key, p, env)) }
        }
    }
    return kept.sorted().toIntArray()
}

internal fun exactKey(ph: Pheno, key: DedupeKey, p: DedupeParams, env: EvolutionEnvironment): Any = when (key) {
    DedupeKey.BOUNDS, DedupeKey.PERCENTILES, DedupeKey.ROUNDED -> boundsKey(ph.genotype(), key, p.roundStep)
    DedupeKey.ROWS -> Rows.of(ph.genotype(), env)
    DedupeKey.METRICS -> if (ph.isEvaluated) ph.fitness().data().toList() else Any()
    else -> error("not an exact key: $key")
}

/**
 * Removes duplicates from the start population of every generation (Jenetics interceptor `before`). A removed
 * duplicate is replaced by a mutated copy or a random rule ([DedupeParams.replace]) that satisfies the support
 * constraint; the engine evaluates it. Counts replacements and time (the time is part of Jenetics' evolve time).
 */
class PopulationDeduper(
    private val p: DedupeParams,
    private val env: EvolutionEnvironment,
    private val factory: Factory<Genotype<AttributeGene>>,
    private val fixedAttributes: List<Int>,
    /** Tests a new individual against the support constraint and repairs it if needed. */
    private val valid: (Pheno, Long) -> Pheno,
) {
    var replaced = 0L
        private set
    var nanos = 0L
        private set
    var generations = 0L
        private set

    private var rowsCache = IdentityHashMap<Genotype<AttributeGene>, Rows>()

    private fun rows(gt: Genotype<AttributeGene>, next: IdentityHashMap<Genotype<AttributeGene>, Rows>): Rows =
        next.getOrPut(gt) { rowsCache[gt] ?: Rows.of(gt, env) }

    fun clean(start: EvolutionStart<AttributeGene, Vec<DoubleArray>>): EvolutionStart<AttributeGene, Vec<DoubleArray>> {
        val pop = start.population()
        if (pop.isEmpty) return start
        val t0 = System.nanoTime()
        generations++
        val key = p.key!!
        val n = pop.size()
        val nextCache = IdentityHashMap<Genotype<AttributeGene>, Rows>()
        val needRows = key == DedupeKey.ROWS || key == DedupeKey.NEAR
        // preference: best lower bound first, so that among near duplicates the better rule stays
        val order = (0 until n).sortedByDescending { lb(pop[it]) }
        val keptSet: Set<Int> = when (key) {
            DedupeKey.NEAR -> nearKeep(order, { rows(pop[it].genotype(), nextCache) }, p.jaccard).toHashSet()
            else -> {
                val seen = HashSet<Any>()
                order.filter {
                    seen.add(if (key == DedupeKey.ROWS) rows(pop[it].genotype(), nextCache) else exactKey(pop[it], key, p, env))
                }.toHashSet()
            }
        }
        if (needRows) rowsCache = nextCache
        if (keptSet.size == n) { nanos += System.nanoTime() - t0; return start }

        val seenBounds = HashSet<List<Double>>()
        for (i in keptSet) seenBounds += boundsKey(pop[i].genotype(), DedupeKey.BOUNDS, p.roundStep)
        val out = ArrayList<Pheno>(n)
        for (i in 0 until n) {
            if (i in keptSet) { out += pop[i]; continue }
            var gt = replacement(pop[i].genotype())
            var tries = 0
            while (tries < 5 && !seenBounds.add(boundsKey(gt, DedupeKey.BOUNDS, p.roundStep))) { gt = replacement(gt); tries++ }
            out += valid(Phenotype.of(gt, start.generation()), start.generation())
            replaced++
        }
        nanos += System.nanoTime() - t0
        return EvolutionStart.of(ISeq.of(out), start.generation())
    }

    private fun replacement(gt: Genotype<AttributeGene>): Genotype<AttributeGene> = when (p.replace) {
        DedupeReplace.RANDOM -> factory.newInstance()
        DedupeReplace.MUTATE -> mutate(gt)
    }

    /** Every condition of the rule moved as by PercentileAttributeMutator (centre and width in percentiles). */
    private fun mutate(gt: Genotype<AttributeGene>): Genotype<AttributeGene> {
        val lhs = gt[0] as RuleSideChromosome
        val r = RandomRegistry.random()
        val genes = (0 until lhs.length()).map { i ->
            val g = lhs[i]
            if (g.isDefault && g.attributeIndex !in fixedAttributes) g else {
                val width = ((g.pRight - g.pLeft) * (1 + r.nextGaussian() * 0.2)).coerceIn(1e-4, hp.maxWidth)
                val centre = ((g.pLeft + g.pRight) / 2 + r.nextGaussian() * hp.stdMutation).coerceIn(width / 2, 1 - width / 2)
                val pl = centre - width / 2; val pr = centre + width / 2
                g.copy(pLeft = pl, pRight = pr, lowerBound = g.cfg.percentile.value(g.attributeIndex, pl),
                    upperBound = g.cfg.percentile.value(g.attributeIndex, pr))
            }
        }
        return Genotype.of(lhs.newInstance(ISeq.of(genes)))
    }
}

/** Number of individuals of [pop] that duplicate an earlier one, per kind (analysis: stop_calibration.jsonl). */
fun duplicateCounts(pop: ISeq<Pheno>, env: EvolutionEnvironment, rowsCache: MutableMap<List<Double>, Rows>): IntArray {
    val b = HashSet<List<Double>>(); val m = HashSet<List<Double>>(); val r = HashSet<Rows>()
    var db = 0; var dm = 0; var dr = 0
    for (ph in pop) {
        val k = boundsKey(ph.genotype(), DedupeKey.BOUNDS, 1.0)
        if (!b.add(k)) db++
        if (ph.isEvaluated && !m.add(ph.fitness().data().toList())) dm++
        if (!r.add(rowsCache.getOrPut(k) { Rows.of(ph.genotype(), env) })) dr++
    }
    return intArrayOf(db, dm, dr)
}

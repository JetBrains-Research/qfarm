package org.jetbrains.bio.qfarm.evolution.dedupe

import io.jenetics.Genotype
import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.wilsonLower
import org.jetbrains.bio.qfarm.params.DedupeKey
import org.jetbrains.bio.qfarm.params.DedupeParams

/*
 * Duplicate rules (--dedupe rows): rules of a full evolution's final front that select exactly the same rows are
 * reduced to one, once, after the evolution.
 */

private typealias Pheno = Phenotype<AttributeGene, Vec<DoubleArray>>

private fun conditions(gt: Genotype<AttributeGene>): Int {
    val lhs = gt[0] as RuleSideChromosome
    return (0 until lhs.length()).count { !lhs[it].isDefault }
}

/** Covered rows as 64-bit words. */
class Rows(val words: LongArray) {
    override fun equals(other: Any?) = other is Rows && words.contentEquals(other.words)
    override fun hashCode() = words.contentHashCode()

    companion object {
        fun of(gt: Genotype<AttributeGene>, env: EvolutionEnvironment): Rows {
            val b = coveredRows(gt, env.datasetWithHeader.data)
            val w = b.toLongArray()
            return Rows(w.copyOf(maxOf(w.size, (env.datasetWithHeader.data.size + 63) / 64)))
        }
    }
}

private fun lb(p: Pheno): Double {
    if (!p.isEvaluated) return -1.0
    val f = p.fitness().data()
    return wilsonLower(f[0] * f[1], f[0], 1.645)
}

/**
 * Positions of the rules of [front] that are kept (in front order). Among rules with the same covered rows the kept
 * one is that of the earliest epoch, then with the fewest conditions, then with the best Wilson lower bound, then
 * the larger support. All positions with [DedupeKey.OFF].
 */
fun dedupeFront(front: ISeq<Pheno>, epochs: IntArray?, p: DedupeParams, env: EvolutionEnvironment): IntArray {
    val n = front.size()
    if (p.key != DedupeKey.ROWS || n == 0) return IntArray(n) { it }
    val ep = epochs?.takeIf { it.size == n } ?: IntArray(n) { 1 }
    val cond = IntArray(n) { conditions(front[it].genotype()) }
    val order = (0 until n).sortedWith(compareBy<Int>({ ep[it] }, { cond[it] }, { -lb(front[it]) },
        { -(if (front[it].isEvaluated) front[it].fitness().data()[0] else 0.0) }, { it }))
    val seen = HashSet<Rows>()
    return order.filter { seen.add(Rows.of(front[it].genotype(), env)) }.sorted().toIntArray()
}

package org.jetbrains.bio.qfarm.evaluation.scan

import io.jenetics.Genotype
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evaluation.random.buildWindowSizes
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.EvolutionPhase
import org.jetbrains.bio.qfarm.evolution.RuleInitConfig
import org.jetbrains.bio.qfarm.evolution.ScoredFront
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
import org.jetbrains.bio.qfarm.evolution.seedForEvolution
import org.jetbrains.bio.qfarm.evolution.selection.fittedScoresOfRowSets
import org.jetbrains.bio.qfarm.params.CheapScanParams
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.MultimodalityParams
import org.jetbrains.bio.qfarm.params.RocComparisonMode
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.params.hp
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.BitSet
import java.util.SplittableRandom
import kotlin.math.floor
import kotlin.math.pow

/**
 * One box found by the scan: a closed interval per attribute, i.e. the conditions of a QFARM rule. `pLo`/`pHi` are
 * the percentile positions of the bounds, as the genes store them. [rows], [support] and [positives] are counted on
 * all rows with the true labels, with the inclusion test of the rules (bounds widened by 1e-6).
 */
class ScanBox(
    val attributes: IntArray,
    val lo: DoubleArray,
    val hi: DoubleArray,
    val pLo: DoubleArray,
    val pHi: DoubleArray,
    val rows: BitSet,
    val support: Int,
    val positives: Int,
    /** The scan epoch that found the box (as the online epochs of an evolution). */
    val epoch: Int
) {
    val confidence: Double get() = if (support == 0) 0.0 else positives.toDouble() / support
}

/** Result of scanning one candidate attribute set. */
class ScanResult(
    /** AUC of the candidate's row scores (--cheap-score, rule set by --roc-comp), as a cheap evolution's AUC. */
    val auc: Double,
    /** Boxes of the kept epochs. */
    val boxes: List<ScanBox>,
    val epochs: EpochsSummary,
    /** Boxes offered to the Pareto sets, over all epochs. */
    val boxesEvaluated: Long,
    val seconds: Double
)

/** The parent node's rules as the scan uses them: bounds per prefix attribute, covered rows and epoch. */
class ParentRules(
    /** The parent's attributes, in its rules' gene order. */
    val attributes: IntArray,
    val lo: Array<DoubleArray>,
    val hi: Array<DoubleArray>,
    val pLo: Array<DoubleArray>,
    val pHi: Array<DoubleArray>,
    val rows: List<BitSet>,
    val support: IntArray,
    val positives: IntArray,
    val epochs: IntArray
) {
    val size: Int get() = rows.size

    companion object {
        /** null without a parent front (depth 1). */
        fun of(parent: ScoredFront?, env: EvolutionEnvironment): ParentRules? {
            val front = parent?.front ?: return null
            if (front.isEmpty) return null
            val data = env.datasetWithHeader.data
            val labels = env.datasetWithHeader.labels
            val first = front[0].genotype()[0] as RuleSideChromosome
            val attributes = IntArray(first.length()) { first[it].attributeIndex }
            val m = front.size()
            val lo = Array(m) { DoubleArray(attributes.size) }
            val hi = Array(m) { DoubleArray(attributes.size) }
            val pLo = Array(m) { DoubleArray(attributes.size) }
            val pHi = Array(m) { DoubleArray(attributes.size) }
            for (i in 0 until m) {
                val lhs = front[i].genotype()[0] as RuleSideChromosome
                for (g in 0 until lhs.length()) {
                    val gene = lhs[g]
                    val j = attributes.indexOf(gene.attributeIndex)
                    require(j >= 0) { "parent rules must share their attributes" }
                    lo[i][j] = gene.lowerBound; hi[i][j] = gene.upperBound
                    pLo[i][j] = gene.pLeft; pHi[i][j] = gene.pRight
                }
            }
            val rows = front.map { coveredRows(it.genotype(), data) }.toList()
            val support = IntArray(m) { rows[it].cardinality() }
            val positives = IntArray(m) { i -> countPositives(rows[i], labels) }
            val epochs = parent.evolution?.ruleEpochs?.takeIf { it.size == m } ?: IntArray(m) { 1 }
            return ParentRules(attributes, lo, hi, pLo, pHi, rows, support, positives, epochs)
        }
    }
}

private fun countPositives(rows: BitSet, labels: IntArray): Int {
    var k = 0
    var r = rows.nextSetBit(0)
    while (r >= 0) { k += labels[r]; r = rows.nextSetBit(r + 1) }
    return k
}

/**
 * Exact scan of the boxes of one candidate attribute set: the cheap phase without a cheap evolution
 * (`--cheap-phase scan`).
 *
 * Epoch 1 offers boxes from three sources, keeps the best box per support (most positives), thins them to one per bin
 * of the window sizes of the random-AUC baseline, reduces them to their (support, confidence) Pareto set and keeps at
 * most [CheapScanParams.maxBoxes] of it, evenly spread:
 *  - depth 1: windows of rows along the attribute (row resolution; equal values are never split);
 *  - depth 2+: every box of a percentile grid over the attributes (d-dimensional prefix sums);
 *  - depth 2+: windows of the new attribute inside the rows of up to [CheapScanParams.parentRules] parent rules,
 *    evenly spread by support; such a box is the parent rule plus the window.
 *
 * The online epochs of the cheap evolutions then run on the boxes, with the same coverage test, weights, acceptance
 * and cap ([MultimodalityParams]): a later epoch scans again with positives weighted (1 - explained)^power, ranks the
 * boxes by weighted support and weighted confidence (negatives weigh 1, as the weighted fitness of the evolution),
 * accepts a new box only if its Wilson lower bound beats the base rate, and is kept only if it raises the AUC of the
 * best-lower-bound score by at least `minAucGain`.
 *
 * The kept boxes are scored like the rules of a cheap front ([FinalFrontParams.cheapScore], `hp.rocComparison`).
 */
class CheapScan(
    private val env: EvolutionEnvironment,
    private val orders: ColumnOrders,
    private val params: CheapScanParams,
    private val mm: MultimodalityParams,
    private val ff: FinalFrontParams
) {
    private val data = env.datasetWithHeader.data
    private val labels = env.datasetWithHeader.labels
    private val n = data.size
    private val sizeSteps = if (params.windowSizes == 0) hp.popSizeFull else params.windowSizes

    fun scan(attributes: List<Int>, parent: ParentRules?): ScanResult {
        require(attributes.isNotEmpty()) { "attributes must not be empty" }
        require(attributes.distinct().size == attributes.size) { "attributes must not contain duplicates: $attributes" }
        val t0 = System.nanoTime()
        val base = labels.count { it == 1 }.toDouble() / n
        val z = mm.wilsonZ
        val random = SplittableRandom(seedForEvolution(hp.seed, attributes, EvolutionPhase.CHEAP))
        val maxEpochs = mm.cheapMaxEpochs

        val first = boxes(attributes, null, parent, epoch = 1)
        var evaluated = first.evaluated
        val kept = ArrayList(first.boxes)
        val accepted = ArrayList<AcceptedRule>()
        val seen = HashSet<BitSet>()
        for (b in kept) { accepted += AcceptedRule(b.rows, b.support, b.positives, 1); seen += b.rows }

        val records = arrayListOf(EpochRecord(1, true))
        val tests = ArrayList<CoverageTestRecord>()
        val grid = if (attributes.size > mm.maxDimensions || accepted.isEmpty()) null
            else PercentileGrid(data, attributes, env.sortedColumns, PercentileGrid.bins(n, attributes.size, mm.rowsPerCell, mm.minBins, mm.maxBins))
        var aucNow = AUC.compute(labels, bestLowerBoundScores(accepted, n, z))
        var epoch = 1

        while (accepted.isNotEmpty()) {
            val explained = explainedness(accepted, n, base, z)
            val result = if (grid == null) CoverageResult(false, 1.0, 0.0, 0.0, null, skipped = "more than ${mm.maxDimensions} attributes")
                else frontFitTest(grid, labels, frontPredictions(accepted, n, base), base, z, mm.shuffles, random)
            tests += CoverageTestRecord(epoch, result)
            if (!result.go || epoch >= maxEpochs) break

            epoch++
            val weights = DoubleArray(n) { r -> if (labels[r] == 1) (1.0 - explained[r]).pow(mm.weightPower) else 1.0 }
            val next = boxes(attributes, weights, parent, epoch)
            evaluated += next.evaluated
            val newBoxes = next.boxes.filter { b ->
                b.support > 0 && b.rows !in seen &&
                    AcceptedRule(b.rows, b.support, b.positives, epoch).lowerBound(z) > base
            }
            val newRules = newBoxes.map { AcceptedRule(it.rows, it.support, it.positives, epoch) }
            val aucAfter = if (newRules.isEmpty()) aucNow else AUC.compute(labels, bestLowerBoundScores(accepted + newRules, n, z))
            val keep = newRules.isNotEmpty() && aucAfter - aucNow >= mm.minAucGain
            records += EpochRecord(epoch, keep)
            if (!keep) break
            kept += newBoxes
            accepted += newRules
            newBoxes.forEach { seen += it.rows }
            aucNow = aucAfter
        }

        val auc = if (kept.isEmpty()) 0.5 else AUC.compute(labels, scores(kept, parent))
        return ScanResult(auc, kept, EpochsSummary(records, tests, maxEpochs), evaluated, (System.nanoTime() - t0) / 1e9)
    }

    // ------------------------------------------------------------------ scores

    /** Row scores of the boxes as a cheap front's rules: the rule set of `hp.rocComparison`, scored by --cheap-score. */
    internal fun scores(boxes: List<ScanBox>, parent: ParentRules?): DoubleArray {
        class R(val rows: BitSet, val support: Int, val positives: Int, val epoch: Int)
        val child = boxes.map { R(it.rows, it.support, it.positives, it.epoch) }
        val parents = parent?.let { p -> (0 until p.size).map { R(p.rows[it], p.support[it], p.positives[it], p.epochs[it]) } } ?: emptyList()
        val rules: List<R> = when {
            parents.isEmpty() || hp.rocComparison == RocComparisonMode.CHILD -> child
            hp.rocComparison == RocComparisonMode.CHILD_PLUS_PARENT -> parents + child
            else -> {
                // MERGE (as mergeFronts): one Pareto set of the epoch-1 rules of both, the later rules of both added as they are
                val firsts = (parents + child).filter { it.epoch == 1 }
                val pareto = firsts.filter { a ->
                    val ca = a.positives.toDouble() / a.support
                    firsts.none { b ->
                        val cb = b.positives.toDouble() / b.support
                        b.support >= a.support && cb >= ca && (b.support > a.support || cb > ca)
                    }
                }
                pareto + parents.filter { it.epoch > 1 } + child.filter { it.epoch > 1 }
            }
        }
        val score = if (ff.cheapScore) ff.score else RocScore.COUNT
        return when (score) {
            RocScore.FITTED -> fittedScoresOfRowSets(rules.map { it.rows }, labels, ff.fitRidge)
            RocScore.GAIN -> frontPredictions(rules.map { AcceptedRule(it.rows, it.support, it.positives, it.epoch) }, n,
                labels.count { it == 1 }.toDouble() / n)
            RocScore.COUNT -> {
                val s = DoubleArray(n)
                for (r in rules) { var i = r.rows.nextSetBit(0); while (i >= 0) { s[i] += 1.0; i = r.rows.nextSetBit(i + 1) } }
                s
            }
        }
    }

    // ------------------------------------------------------------------ one epoch

    private class BoxSet(val boxes: List<ScanBox>, val evaluated: Long)

    /**
     * Boxes of one epoch. [weights] null = raw counts (epoch 1); otherwise positive row r weighs weights[r] and the
     * boxes are compared by weighted support (negatives + weighted positives) and weighted confidence.
     */
    private fun boxes(attributes: List<Int>, weights: DoubleArray?, parent: ParentRules?, epoch: Int): BoxSet {
        val d = attributes.size
        val minSupport = hp.minSupport.coerceIn(1, n)
        val cap = hp.maxSupport.coerceIn(1, n)
        if (cap < minSupport) return BoxSet(emptyList(), 0)
        val buckets = Buckets(cap, d)
        val pw = DoubleArray(n) { r -> if (labels[r] == 1) weights?.get(r) ?: 1.0 else 0.0 }
        var evaluated = 0L

        val newAttr = attributes.last()
        if (d == 1) {
            evaluated += windows(orders.of(newAttr).order, newAttr, d - 1, pw, minSupport, cap, buckets) { _, _ -> }
        } else {
            evaluated += grid(attributes, pw, minSupport, cap, buckets)
            if (parent != null && params.parentRules > 0) {
                val prefixIdx = IntArray(d - 1) { j -> parent.attributes.indexOf(attributes[j]) }
                if (prefixIdx.all { it >= 0 }) {
                    val order = orders.of(newAttr).order
                    for (i in thinBySupport(parent.support, params.parentRules)) {
                        val inRule = parent.rows[i]
                        if (inRule.cardinality() < minSupport) continue
                        val sorted = IntArray(inRule.cardinality())
                        var k = 0
                        for (row in order) if (inRule.get(row)) sorted[k++] = row
                        evaluated += windows(sorted, newAttr, d - 1, pw, minSupport, cap, buckets) { b, at ->
                            for (j in 0 until d - 1) {
                                val q = prefixIdx[j]
                                b.lo[at + j] = parent.lo[i][q]; b.hi[at + j] = parent.hi[i][q]
                                b.pLo[at + j] = parent.pLo[i][q]; b.pHi[at + j] = parent.pHi[i][q]
                            }
                        }
                    }
                }
            }
        }

        val sizes = buildWindowSizes(minSupport, cap, n, sizeSteps)

        val staircase = buckets.pareto(sizes)
        // at most maxBoxes, evenly spread over the staircase (both ends kept): neighbouring boxes differ by a few rows
        val chosen = if (staircase.size <= params.maxBoxes) staircase
            else IntArray(params.maxBoxes) { i -> staircase[(i.toLong() * (staircase.size - 1) / (params.maxBoxes - 1)).toInt()] }
        val out = ArrayList<ScanBox>(chosen.size)
        for (s in chosen) {
            val at = s * d
            val lo = DoubleArray(d) { buckets.lo[at + it] }
            val hi = DoubleArray(d) { buckets.hi[at + it] }
            val rows = rowsOf(attributes, lo, hi)
            out += ScanBox(attributes.toIntArray(), lo, hi,
                DoubleArray(d) { buckets.pLo[at + it] }, DoubleArray(d) { buckets.pHi[at + it] },
                rows, rows.cardinality(), countPositives(rows, labels), epoch)
        }
        return BoxSet(out, evaluated)
    }

    /** The rows inside a box: closed intervals widened by 1e-6, the test of the rules (coveredRows). */
    private fun rowsOf(attributes: List<Int>, lo: DoubleArray, hi: DoubleArray): BitSet {
        val eps = 1e-6
        val out = BitSet(n)
        for (r in 0 until n) {
            val row = data[r]
            var inside = true
            for (j in attributes.indices) {
                val v = row[attributes[j]]
                if (v < lo[j] - eps || v > hi[j] + eps) { inside = false; break }
            }
            if (inside) out.set(r)
        }
        return out
    }

    private fun percentileOf(pos: Int): Double = if (n <= 1) 0.0 else pos.toDouble() / (n - 1)

    // ------------------------------------------------------------------ windows along one attribute

    /**
     * Windows of [sorted] (rows in ascending order of [attr]; all rows, or the rows of a parent rule or box) offered to
     * [buckets] as attribute [slot] of the box; [prefix] writes the bounds of the other attributes.
     * Up to `groupEnumerationLimit` distinct values every window of whole value groups is offered; above, the best
     * window (most weighted positives) per window size, widened to whole value groups.
     * Returns the number of windows offered.
     */
    private fun windows(
        sorted: IntArray,
        attr: Int,
        slot: Int,
        pw: DoubleArray,
        minSupport: Int,
        cap: Int,
        buckets: Buckets,
        prefix: (Buckets, Int) -> Unit
    ): Long {
        val m = sorted.size
        if (m < minSupport) return 0
        val col = orders.of(attr)
        val value = DoubleArray(m) { data[sorted[it]][attr] }
        // value groups within [sorted]
        val gStart = IntArray(m)
        val gEnd = IntArray(m)
        var groups = 0
        run {
            var p = 0
            while (p < m) {
                var q = p + 1
                while (q < m && value[q] == value[p]) q++
                for (i in p until q) { gStart[i] = p; gEnd[i] = q }
                groups++
                p = q
            }
        }
        val pos = IntArray(m + 1)
        val wp = DoubleArray(m + 1)
        for (i in 0 until m) {
            pos[i + 1] = pos[i] + labels[sorted[i]]
            wp[i + 1] = wp[i] + pw[sorted[i]]
        }
        val maxWidth = hp.maxWidth
        var offered = 0L

        fun offer(start: Int, end: Int) {
            val s = end - start
            if (s < minSupport || s > cap) return
            // global percentiles of the bounds: first and last position of their value groups
            val pL = percentileOf(col.groupStart[col.rank[sorted[start]]])
            val pR = percentileOf(col.groupEnd[col.rank[sorted[end - 1]]] - 1)
            if (pR - pL > maxWidth) return
            offered++
            buckets.offer(s, pos[end] - pos[start], wp[end] - wp[start]) { b, at ->
                prefix(b, at)
                b.lo[at + slot] = value[start]; b.hi[at + slot] = value[end - 1]
                b.pLo[at + slot] = pL; b.pHi[at + slot] = pR
            }
        }

        if (groups <= params.groupEnumerationLimit) {
            val starts = ArrayList<Int>(groups)
            var p = 0
            while (p < m) { starts += p; p = gEnd[p] }
            for (i in starts.indices) for (j in i until starts.size) {
                val end = gEnd[starts[j]]
                if (end - starts[i] > cap) break
                offer(starts[i], end)
            }
        } else {
            for (size in buildWindowSizes(minSupport, minOf(cap, m), m, sizeSteps)) {
                if (size > m) break
                var best = -1.0
                var bestStart = 0
                for (start in 0..m - size) {
                    val v = wp[start + size] - wp[start]
                    if (v > best) { best = v; bestStart = start }
                }
                offer(gStart[bestStart], gEnd[bestStart + size - 1])
            }
        }
        return offered
    }

    // ------------------------------------------------------------------ grid boxes (depth >= 2)

    /** Bins per attribute of the grid for d attributes. */
    fun gridBins(d: Int): Int = floor((n.toDouble() / params.rowsPerCell).pow(1.0 / d)).toInt().coerceIn(2, params.maxBins)

    private class DimBins(val rowBin: IntArray, val loVal: DoubleArray, val hiVal: DoubleArray, val pLo: DoubleArray, val pHi: DoubleArray)

    /**
     * Equal-count bins of one attribute, aligned to value groups (equal values share a bin). For bin b: loVal/pLo of
     * the first non-empty bin >= b, hiVal/pHi of the last non-empty bin <= b (a box with rows always has both).
     */
    private fun bins(attr: Int, k: Int): DimBins {
        val col = orders.of(attr)
        val binOfPos = IntArray(n) { p -> minOf(k - 1, (col.groupStart[p].toLong() * k / n).toInt()) }
        val rowBin = IntArray(n) { row -> binOfPos[col.rank[row]] }
        val first = IntArray(k) { -1 }
        val last = IntArray(k) { -1 }
        for (p in 0 until n) { val b = binOfPos[p]; if (first[b] < 0) first[b] = p; last[b] = p }
        val loVal = DoubleArray(k); val pLo = DoubleArray(k)
        val hiVal = DoubleArray(k); val pHi = DoubleArray(k)
        var next = -1
        for (b in k - 1 downTo 0) {
            if (first[b] >= 0) next = first[b]
            if (next >= 0) { loVal[b] = orders.valueAt(attr, next); pLo[b] = percentileOf(next) }
        }
        var prev = -1
        for (b in 0 until k) {
            if (last[b] >= 0) prev = last[b]
            if (prev >= 0) { hiVal[b] = orders.valueAt(attr, prev); pHi[b] = percentileOf(prev) }
        }
        return DimBins(rowBin, loVal, hiVal, pLo, pHi)
    }

    /** Every box of the grid over [attributes] (at most maxWidth of the bins per side), offered to [buckets]. */
    private fun grid(attributes: List<Int>, pw: DoubleArray, minSupport: Int, cap: Int, buckets: Buckets): Long {
        val d = attributes.size
        val k = gridBins(d)
        val maxLen = maxOf(1, floor(hp.maxWidth * k).toInt())
        val dims = Array(d) { bins(attributes[it], k) }

        // prefix sums over the (k+1)^d table (index b+1 per dimension): rows, positives, weighted positives
        val stride = IntArray(d) { i -> (k + 1).toDouble().pow(i).toInt() }
        val size = (k + 1).toDouble().pow(d).toInt()
        val cnt = IntArray(size)
        val pos = IntArray(size)
        val wps = DoubleArray(size)
        for (r in 0 until n) {
            var t = 0
            for (i in 0 until d) t += (dims[i].rowBin[r] + 1) * stride[i]
            cnt[t]++
            pos[t] += labels[r]
            wps[t] += pw[r]
        }
        for (i in 0 until d) {
            val s = stride[i]
            for (t in 0 until size) if ((t / s) % (k + 1) >= 1) {
                cnt[t] += cnt[t - s]; pos[t] += pos[t - s]; wps[t] += wps[t - s]
            }
        }

        val intervals = ArrayList<IntArray>()
        for (lo in 0 until k) for (hi in lo until minOf(k, lo + maxLen)) intervals += intArrayOf(lo, hi)
        val outer = d - 1
        val corners = 1 shl outer
        val sign = IntArray(corners) { c -> if ((outer - Integer.bitCount(c)) % 2 == 0) 1 else -1 }
        val choice = IntArray(outer)
        val last = stride[d - 1]
        val mc = IntArray(k + 1); val mp = IntArray(k + 1); val mw = DoubleArray(k + 1)
        var offered = 0L

        while (true) {
            // marginal over the last dimension for the chosen outer intervals (inclusion-exclusion over the corners)
            java.util.Arrays.fill(mc, 0); java.util.Arrays.fill(mp, 0); java.util.Arrays.fill(mw, 0.0)
            for (c in 0 until corners) {
                var base = 0
                for (i in 0 until outer) {
                    val iv = intervals[choice[i]]
                    base += (if ((c shr i) and 1 == 1) iv[1] + 1 else iv[0]) * stride[i]
                }
                val sg = sign[c]
                for (b in 0 until k) {
                    val h = base + (b + 1) * last
                    val l = base + b * last
                    mc[b + 1] += sg * (cnt[h] - cnt[l]); mp[b + 1] += sg * (pos[h] - pos[l]); mw[b + 1] += sg * (wps[h] - wps[l])
                }
            }
            for (b in 1..k) { mc[b] += mc[b - 1]; mp[b] += mp[b - 1]; mw[b] += mw[b - 1] }

            for (lo in 0 until k) for (hi in lo..minOf(k - 1, lo + maxLen - 1)) {
                val s = mc[hi + 1] - mc[lo]
                if (s < minSupport || s > cap) continue
                offered++
                buckets.offer(s, mp[hi + 1] - mp[lo], mw[hi + 1] - mw[lo]) { bk, at ->
                    for (i in 0 until d) {
                        val bl = if (i < outer) intervals[choice[i]][0] else lo
                        val bh = if (i < outer) intervals[choice[i]][1] else hi
                        bk.lo[at + i] = dims[i].loVal[bl]; bk.pLo[at + i] = dims[i].pLo[bl]
                        bk.hi[at + i] = dims[i].hiVal[bh]; bk.pHi[at + i] = dims[i].pHi[bh]
                    }
                }
            }

            var i = 0
            while (i < outer) { choice[i]++; if (choice[i] < intervals.size) break; choice[i] = 0; i++ }
            if (i == outer) break
        }
        return offered
    }

    companion object {
        /** At most [limit] indices of [support], evenly spread over the support order. */
        fun thinBySupport(support: IntArray, limit: Int): List<Int> {
            val order = support.indices.sortedBy { support[it] }
            if (order.size <= limit) return order
            return List(limit) { i -> order[(i.toLong() * (order.size - 1) / (limit - 1).coerceAtLeast(1)).toInt()] }.distinct()
        }

        /**
         * A box as a genotype of an evolution over [cfg]'s attributes, or null when it breaks a gene constraint (for
         * example wider than `hp.maxWidth`), so that no seed is silently repaired.
         */
        fun seedGenotype(box: ScanBox, cfg: RuleInitConfig): Genotype<AttributeGene>? {
            val genes = ArrayList<AttributeGene>(cfg.fixedAttributes.size)
            for (idx in cfg.fixedAttributes) {
                val i = box.attributes.indexOf(idx)
                if (i < 0) return null
                val gene = AttributeGene(idx, box.lo[i], box.hi[i], cfg.bounds[idx][0], cfg.bounds[idx][1], box.pLo[i], box.pHi[i], cfg)
                if (!gene.isValid()) return null
                genes += gene
            }
            val chromosome = RuleSideChromosome(ISeq.of(genes), cfg)
            return if (chromosome.isValid()) Genotype.of(chromosome) else null
        }

        /** At most [limit] boxes, evenly spread over the list, so that a long staircase leaves room for other seeds. */
        fun thinSeeds(boxes: List<ScanBox>, limit: Int): List<ScanBox> {
            if (limit <= 0) return emptyList()
            if (boxes.size <= limit) return boxes
            return List(limit) { i -> boxes[(i.toLong() * boxes.size / limit).toInt()] }
        }
    }
}

/**
 * The best box per support value (most weighted positives; raw positives kept for the weighted support) with its
 * bounds, and the Pareto sweep over them.
 */
internal class Buckets(private val cap: Int, val d: Int) {
    @PublishedApi internal val wBest = DoubleArray(cap + 1) { -1.0 }
    @PublishedApi internal val pBest = IntArray(cap + 1)
    val lo = DoubleArray((cap + 1) * d)
    val hi = DoubleArray((cap + 1) * d)
    val pLo = DoubleArray((cap + 1) * d)
    val pHi = DoubleArray((cap + 1) * d)

    inline fun offer(support: Int, positives: Int, weightedPositives: Double, write: (Buckets, Int) -> Unit) {
        if (weightedPositives > wBest[support]) {
            wBest[support] = weightedPositives
            pBest[support] = positives
            write(this, support * d)
        }
    }

    private fun wSupport(s: Int): Double = (s - pBest[s]) + wBest[s]
    private fun wConf(s: Int): Double = wSupport(s).let { if (it <= 0.0) 0.0 else wBest[s] / it }

    /**
     * Supports of the boxes kept: one per bin (previous size, size] of [sizes] (the one of highest weighted
     * confidence), then the Pareto set by weighted support and weighted confidence (with weights 1: support and
     * confidence), in descending weighted support.
     */
    fun pareto(sizes: List<Int>): IntArray {
        val reps = ArrayList<Int>()
        var prev = 0
        for (cut in sizes) {
            val top = minOf(cut, cap)
            var bestS = -1
            var bestC = -1.0
            for (s in (prev + 1)..top) {
                if (wBest[s] < 0) continue
                val c = wConf(s)
                if (c > bestC) { bestC = c; bestS = s }
            }
            if (bestS > 0) reps += bestS
            prev = top
            if (prev >= cap) break
        }
        for (s in (prev + 1)..cap) if (wBest[s] >= 0) reps += s

        val kept = ArrayList<Int>()
        var bestC = -1.0
        for (s in reps.sortedByDescending { wSupport(it) }) {
            val c = wConf(s)
            if (c > bestC) { kept += s; bestC = c }
        }
        return kept.toIntArray()
    }
}

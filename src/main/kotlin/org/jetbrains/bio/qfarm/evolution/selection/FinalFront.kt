package org.jetbrains.bio.qfarm.evolution.selection

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.GLOBAL_ENV
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.coverage.AcceptedRule
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.frontPredictions
import org.jetbrains.bio.qfarm.evolution.coverage.wilsonLower
import org.jetbrains.bio.qfarm.params.EpochSplit
import org.jetbrains.bio.qfarm.params.FinalFrontMode
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.BitSet
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/*
 * Final rule list of a node (--final-front, --roc-score). See FinalFrontParams for what the selected rules drive.
 * The evolution itself is never changed: the selection runs on the finished front, children are seeded with all rules.
 */

typealias RulePhenotype = Phenotype<AttributeGene, Vec<DoubleArray>>

/** Covered rows, support, positives and number of conditions of every rule of a front. */
class RuleRows(val rows: List<BitSet>, val support: IntArray, val positives: IntArray, val conditions: IntArray) {
    val size: Int get() = rows.size
    fun confidence(i: Int): Double = if (support[i] == 0) 0.0 else positives[i].toDouble() / support[i]

    companion object {
        fun of(front: ISeq<RulePhenotype>, env: EvolutionEnvironment): RuleRows = org.jetbrains.bio.qfarm.util.Timings.time("FIT.rule_rows") { ofImpl(front, env) }

        private fun ofImpl(front: ISeq<RulePhenotype>, env: EvolutionEnvironment): RuleRows {
            val data = env.datasetWithHeader.data
            val labels = env.datasetWithHeader.labels
            val rows = front.map { coveredRows(it.genotype(), data) }.toList()
            val support = IntArray(rows.size) { rows[it].cardinality() }
            val positives = IntArray(rows.size) { i ->
                var k = 0; var r = rows[i].nextSetBit(0)
                while (r >= 0) { k += labels[r]; r = rows[i].nextSetBit(r + 1) }
                k
            }
            val conditions = IntArray(rows.size) { i ->
                val lhs = front[i].genotype()[0] as RuleSideChromosome
                (0 until lhs.length()).count { !lhs[it].isDefault }
            }
            return RuleRows(rows, support, positives, conditions)
        }
    }
}

/** Outcome of the selection, kept for tree.jsonl. */
data class FinalSelection(
    /** Reported rules (in the order of the evolution's front). */
    val front: ISeq<RulePhenotype>,
    /** Epoch of each reported rule; null when the evolution ran without epochs. */
    val epochs: IntArray?,
    /** Weight of each reported rule in the fitted score (LASSO modes, or score FITTED); null otherwise. */
    val weights: DoubleArray?,
    val intercept: Double?,
    /** Rules of the evolution that are not reported, with their epoch and why. */
    val dropped: ISeq<RulePhenotype>,
    val droppedEpochs: IntArray?,
    val droppedReasons: List<String>,
    val mode: FinalFrontMode,
    val k: Int,
    /** THIN: rules per epoch (index 0 = epoch 1). */
    val quotas: IntArray? = null,
    /** LASSO: penalty at which the selection was taken. */
    val lambda: Double? = null,
    /** LASSO: rules kept without penalty. */
    val protectedCount: Int = 0,
    val duplicates: Int = 0,
    /** Wall-clock time of the selection. */
    val seconds: Double = 0.0,
    /** Fitted weights: the fit reached the optimum (projected gradient below the tolerance); null without a fit. */
    val fitConverged: Boolean? = null,
    /** Largest projected-gradient component at the end of the fit (0 at the optimum). */
    val fitKkt: Double? = null,
    /** The fitted score ranked the training rows clearly worse than the count score, so the count score is used (all weights 1). */
    val fitFallback: Boolean = false,
)

/** Select the reported rules of a FULL evolution's front. */
fun selectFinalFront(
    front: ISeq<RulePhenotype>,
    ruleEpochs: IntArray?,
    populationSize: Int,
    params: FinalFrontParams,
    env: EvolutionEnvironment = GLOBAL_ENV,
    /** --dedupe already cleaned [front] (or asked to keep duplicates): skip the covered-rows step. */
    dedupeDone: Boolean = false,
): FinalSelection {
    val n = front.size()
    val labels = env.datasetWithHeader.labels
    val nRows = labels.size
    val epochs = ruleEpochs?.takeIf { it.size == n }
    val ep = epochs ?: IntArray(n) { 1 }
    val rr = RuleRows.of(front, env)

    fun build(chosen: IntArray, reasons: Map<Int, String>, fit: Weights?, k: Int,
              quotas: IntArray? = null, lambda: Double? = null, protectedCount: Int = 0, duplicates: Int = 0): FinalSelection {
        val sorted = chosen.sorted()
        val chosenSet = sorted.toHashSet()
        val dropped = (0 until n).filter { it !in chosenSet }
        return FinalSelection(
            front = ISeq.of(sorted.map { front[it] }),
            epochs = epochs?.let { e -> IntArray(sorted.size) { e[sorted[it]] } },
            weights = fit?.weights,
            intercept = fit?.intercept,
            dropped = ISeq.of(dropped.map { front[it] }),
            droppedEpochs = epochs?.let { e -> IntArray(dropped.size) { e[dropped[it]] } },
            droppedReasons = dropped.map { reasons[it] ?: "not selected" },
            mode = params.mode, k = k, quotas = quotas, lambda = lambda,
            protectedCount = protectedCount, duplicates = duplicates,
            fitConverged = fit?.converged, fitKkt = fit?.kkt, fitFallback = fit?.fallback ?: false,
        )
    }

    if (n == 0) return build(IntArray(0), emptyMap(), null, 0)

    if (params.mode == FinalFrontMode.ALL) {
        val all = IntArray(n) { it }
        val fit = if (params.score == RocScore.FITTED) checkedFit(rr, all, labels, nonNegative = true, params) else null
        return build(all, emptyMap(), fit, n)
    }

    // identical covered rows: keep the simplest rule (fewest conditions), then the earliest epoch
    val reasons = HashMap<Int, String>()
    val firstOf = HashMap<BitSet, Int>()
    if (!dedupeDone) for (i in (0 until n).sortedWith(compareBy({ rr.conditions[it] }, { ep[it] }, { it }))) {
        val prev = firstOf.putIfAbsent(rr.rows[i], i)
        if (prev != null) reasons[i] = "duplicate of rule $prev"
    }
    val unique = (0 until n).filter { it !in reasons }.toIntArray()
    val duplicates = n - unique.size
    val k = params.kFor(unique.count { ep[it] == 1 }, populationSize, nRows)

    return when (params.mode) {
        FinalFrontMode.THIN -> {
            val (chosen, quotas) = thin(rr, unique, ep, k, params.split, labels, reasons, params.thinProtect)
            val fit = if (params.score == RocScore.FITTED) checkedFit(rr, chosen, labels, nonNegative = true, params) else null
            build(chosen, reasons, fit, k, quotas = quotas, duplicates = duplicates)
        }
        FinalFrontMode.LASSO, FinalFrontMode.LASSO_SIGNED -> {
            val signed = params.mode == FinalFrontMode.LASSO_SIGNED
            val protect = if (signed) IntArray(0) else protectedRules(rr, unique, ep, params.protectTop)
            val path = lassoToK(rr, unique, protect, labels, k, alpha = 1.0 - params.ridgeShare, nonNegative = !signed)
            val inPath = path.chosen.toHashSet()
            for (i in unique) if (i !in inPath) reasons[i] = "zero weight in the lasso"
            val fit = checkedFit(rr, path.chosen, labels, nonNegative = !signed, params)
            build(path.chosen, reasons, fit, k, lambda = path.lambda,
                protectedCount = protect.size, duplicates = duplicates)
        }
        FinalFrontMode.ALL -> error("unreachable")
    }
}

/**
 * Scores of the rows from [front] (ROC, AUC, DeLong). [weights], when given, must belong to [front]
 * (same rules, same order); otherwise FITTED refits them.
 */
fun finalScores(
    front: ISeq<RulePhenotype>,
    params: FinalFrontParams,
    weights: DoubleArray? = null,
    env: EvolutionEnvironment = GLOBAL_ENV,
): DoubleArray {
    if (params.score == RocScore.COUNT || front.isEmpty) return computeFrontScores(front, env)
    val labels = env.datasetWithHeader.labels
    val rr = RuleRows.of(front, env)
    return when (params.score) {
        RocScore.GAIN -> gainScores(rr, labels)
        RocScore.FITTED -> {
            val w = weights?.takeIf { it.size == rr.size }
                ?: checkedFit(rr, IntArray(rr.size) { it }, labels,
                    nonNegative = params.mode != FinalFrontMode.LASSO_SIGNED, params).weights
            val s = DoubleArray(labels.size)
            for (i in 0 until rr.size) if (w[i] != 0.0) {
                var r = rr.rows[i].nextSetBit(0)
                while (r >= 0) { s[r] += w[i]; r = rr.rows[i].nextSetBit(r + 1) }
            }
            s
        }
        RocScore.COUNT -> error("unreachable")
    }
}

/**
 * Fitted score of rows covered by arbitrary row sets (used by the level-1 random baseline with --roc-score fitted):
 * non-negative logistic weights refitted on [rows], score = sum of the weights of the covering sets.
 */
fun fittedScoresOfRowSets(rows: List<BitSet>, labels: IntArray, ridge: Double): DoubleArray {
    val support = IntArray(rows.size) { rows[it].cardinality() }
    val positives = IntArray(rows.size) { i ->
        var k = 0; var r = rows[i].nextSetBit(0)
        while (r >= 0) { k += labels[r]; r = rows[i].nextSetBit(r + 1) }
        k
    }
    val rr = RuleRows(rows, support, positives, IntArray(rows.size) { 1 })
    val w = checkedFit(rr, IntArray(rows.size) { it }, labels, nonNegative = true, FinalFrontParams(fitRidge = ridge)).weights
    val s = DoubleArray(labels.size)
    for (i in rows.indices) if (w[i] != 0.0) {
        var r = rows[i].nextSetBit(0)
        while (r >= 0) { s[r] += w[i]; r = rows[i].nextSetBit(r + 1) }
    }
    return s
}

/** Confidence of the most specific covering rule, base rate if none (the coverage test's prediction). */
fun gainScores(rr: RuleRows, labels: IntArray, subset: IntArray = IntArray(rr.size) { it }): DoubleArray {
    val base = labels.sum().toDouble() / labels.size
    val rules = subset.map { AcceptedRule(rr.rows[it], rr.support[it], rr.positives[it], 1) }
    return frontPredictions(rules, labels.size, base)
}

// =====================================================================================================
// THIN: per epoch, the hypervolume-maximising subset of its Pareto set
// =====================================================================================================

internal fun thin(
    rr: RuleRows, candidates: IntArray, ep: IntArray, k: Int, split: EpochSplit, labels: IntArray,
    reasons: MutableMap<Int, String>, protectBest: Int = 0,
): Pair<IntArray, IntArray> {
    val base = labels.sum().toDouble() / labels.size
    val maxEpoch = candidates.maxOf { ep[it] }
    val pareto = Array(maxEpoch) { e ->
        val ofEpoch = candidates.filter { ep[it] == e + 1 }
        val nd = paretoSet(ofEpoch, rr)
        for (i in ofEpoch) if (i !in nd) reasons[i] = "dominated within epoch ${e + 1}"
        nd
    }
    val sizes = IntArray(maxEpoch) { pareto[it].size }
    val weights = when (split) {
        EpochSplit.SIZE -> DoubleArray(maxEpoch) { sizes[it].toDouble() }
        EpochSplit.EQUAL -> DoubleArray(maxEpoch) { if (sizes[it] > 0) 1.0 else 0.0 }
        EpochSplit.GAIN -> {
            val auc = DoubleArray(maxEpoch + 1) { 0.5 }
            for (e in 1..maxEpoch) {
                val upTo = candidates.filter { ep[it] <= e }.toIntArray()
                auc[e] = AUC.compute(labels, gainScores(rr, labels, upTo))
            }
            DoubleArray(maxEpoch) { if (sizes[it] > 0) max(auc[it + 1] - auc[it], 1e-3) else 0.0 }
        }
    }
    val quotas = splitQuota(k, sizes, weights)
    val chosen = ArrayList<Int>()
    for (e in 0 until maxEpoch) {
        val pts = pareto[e]
        // rules with the best Wilson lower bound are kept first; the hypervolume fills the rest of the quota
        val kept = pts.sortedByDescending { wilsonLower(rr.positives[it].toDouble(), rr.support[it].toDouble(), 1.645) }
            .take(minOf(protectBest, quotas[e]))
        val rest = pts.filter { it !in kept }
        val pick = hypervolumeSubset(
            DoubleArray(rest.size) { rr.support[rest[it]].toDouble() / labels.size },
            DoubleArray(rest.size) { rr.confidence(rest[it]) }, quotas[e] - kept.size, base)
        val picked = (pick.map { rest[it] } + kept).toHashSet()
        for (i in pts) if (i in picked) chosen += i else reasons[i] = "thinned (epoch ${e + 1}, ${quotas[e]} of ${pts.size} kept)"
    }
    return chosen.toIntArray() to quotas
}

/** Rules not dominated in (support, confidence); among equal points the first is kept. */
internal fun paretoSet(idx: List<Int>, rr: RuleRows): List<Int> {
    val out = ArrayList<Int>()
    for (i in idx) {
        val si = rr.support[i]; val ci = rr.confidence(i)
        val dominated = idx.any { j ->
            j != i && rr.support[j] >= si && rr.confidence(j) >= ci &&
                (rr.support[j] > si || rr.confidence(j) > ci || j < i)
        }
        if (!dominated) out += i
    }
    return out
}

/**
 * Split [k] between groups in proportion to [weights], at most [sizes] each, at least min(2, size) for every
 * non-empty group (largest remainders). All rules when the groups together have at most k.
 */
internal fun splitQuota(k: Int, sizes: IntArray, weights: DoubleArray): IntArray {
    val g = sizes.size
    if (sizes.sum() <= k) return sizes.copyOf()
    val q = IntArray(g) { minOf(2, sizes[it]) }
    var left = k - q.sum()
    if (left <= 0) return q
    while (left > 0) {
        val open = (0 until g).filter { q[it] < sizes[it] }
        if (open.isEmpty()) break
        val wSum = open.sumOf { weights[it] }
        val total = left + open.sumOf { q[it] }
        // target share of each open group; give one rule to the group furthest below its target
        val best = open.maxBy { i ->
            val target = if (wSum > 0) total * weights[i] / wSum else total.toDouble() / open.size
            target - q[i]
        }
        q[best]++; left--
    }
    return q
}

/**
 * Exact 2-D hypervolume subset selection: the [k] points that maximise the area dominated with reference
 * point (0, [base]); x = support (larger is better), y = confidence (larger is better). Dynamic programme
 * over the points sorted by x (on a Pareto set y then decreases). Returns indices into the input.
 */
internal fun hypervolumeSubset(x: DoubleArray, y: DoubleArray, k: Int, base: Double): IntArray {
    val m = x.size
    if (k >= m) return IntArray(m) { it }
    if (k <= 0) return IntArray(0)
    val order = (0 until m).sortedWith(compareBy({ x[it] }, { -y[it] }))
    val xs = DoubleArray(m) { x[order[it]] }
    val hs = DoubleArray(m) { max(y[order[it]] - base, 0.0) }
    // f[j][i]: best area with j+1 points, the largest-x one being i
    val f = Array(k) { DoubleArray(m) { Double.NEGATIVE_INFINITY } }
    val from = Array(k) { IntArray(m) { -1 } }
    for (i in 0 until m) f[0][i] = xs[i] * hs[i]
    for (j in 1 until k) for (i in j until m) {
        var best = Double.NEGATIVE_INFINITY; var arg = -1
        for (l in j - 1 until i) {
            val v = f[j - 1][l] + (xs[i] - xs[l]) * hs[i]
            if (v > best) { best = v; arg = l }
        }
        f[j][i] = best; from[j][i] = arg
    }
    var i = (0 until m).maxBy { f[k - 1][it] }
    val out = ArrayList<Int>()
    for (j in k - 1 downTo 0) { out += order[i]; if (j > 0) i = from[j][i] }
    return out.reversed().toIntArray()
}

// =====================================================================================================
// LASSO: logistic elastic net on the rule indicators, path to K rules, relaxed refit
// =====================================================================================================

/** The [top] most confident rules of every epoch (ties: larger support). */
internal fun protectedRules(rr: RuleRows, candidates: IntArray, ep: IntArray, top: Int): IntArray {
    if (top == 0) return IntArray(0)
    return candidates.groupBy { ep[it] }.values.flatMap { g ->
        g.sortedWith(compareByDescending<Int> { rr.confidence(it) }.thenByDescending { rr.support[it] }).take(top)
    }.toIntArray()
}

/** Rows aggregated by the set of rules covering them (binary features make rows with equal patterns equal). */
internal class PatternData(rr: RuleRows, cols: IntArray, labels: IntArray) {
    val nRows = labels.size
    val count: DoubleArray
    val positives: DoubleArray
    /** For each column (index into cols), the patterns it covers. */
    val colPatterns: Array<IntArray>

    init {
        val rowCols = Array(nRows) { BitSet() }
        for ((c, i) in cols.withIndex()) {
            var r = rr.rows[i].nextSetBit(0)
            while (r >= 0) { rowCols[r].set(c); r = rr.rows[i].nextSetBit(r + 1) }
        }
        val id = HashMap<BitSet, Int>()
        val cnt = ArrayList<Double>(); val pos = ArrayList<Double>()
        for (r in 0 until nRows) {
            val p = id.getOrPut(rowCols[r]) { cnt += 0.0; pos += 0.0; cnt.size - 1 }
            cnt[p] = cnt[p] + 1.0; pos[p] = pos[p] + labels[r]
        }
        count = cnt.toDoubleArray(); positives = pos.toDoubleArray()
        val lists = Array(cols.size) { ArrayList<Int>() }
        for ((bits, p) in id) { var c = bits.nextSetBit(0); while (c >= 0) { lists[c] += p; c = bits.nextSetBit(c + 1) } }
        colPatterns = Array(cols.size) { lists[it].sorted().toIntArray() }
    }

    val patterns: Int get() = count.size
}

internal class LogisticFit(val weights: DoubleArray, val intercept: Double)

/**
 * Penalised logistic regression on [d] (mean deviance / 2 + penalty), coordinate descent on IRLS quadratic
 * approximations. Penalty of column j: lambda * pen[j] * (alpha |w| + (1 - alpha) w^2 / 2) + ridge w^2 / 2.
 */
internal fun fitLogistic(
    d: PatternData, lambda: Double, alpha: Double, pen: DoubleArray, ridge: Double, nonNegative: Boolean,
    start: LogisticFit? = null, maxOuter: Int = 50, maxInner: Int = 500, tol: Double = 1e-7,
): LogisticFit {
    val p = d.colPatterns.size
    val nP = d.patterns
    val nr = d.nRows.toDouble()
    val w = start?.weights?.copyOf() ?: DoubleArray(p)
    val ybar = d.positives.sum() / nr
    var b = start?.intercept ?: ln(max(ybar, 1e-9) / max(1 - ybar, 1e-9))
    val eta = DoubleArray(nP) { b }
    for (j in 0 until p) if (w[j] != 0.0) for (q in d.colPatterns[j]) eta[q] += w[j]
    val v = DoubleArray(nP); val res = DoubleArray(nP)
    for (outer in 0 until maxOuter) {
        for (q in 0 until nP) {
            val mu = 1.0 / (1.0 + exp(-eta[q]))
            v[q] = max(d.count[q] * mu * (1 - mu), 1e-5 * d.count[q])
            res[q] = (d.positives[q] - d.count[q] * mu) / v[q]        // working residual z - eta
        }
        var outerChange = 0.0
        for (inner in 0 until maxInner) {
            var maxChange = 0.0
            // intercept (unpenalised)
            var sv = 0.0; var svr = 0.0
            for (q in 0 until nP) { sv += v[q]; svr += v[q] * res[q] }
            val db = svr / sv
            if (db != 0.0) { b += db; for (q in 0 until nP) res[q] -= db; maxChange = max(maxChange, sv / nr * db * db) }
            for (j in 0 until p) {
                val cols = d.colPatterns[j]
                if (cols.isEmpty()) continue
                var a = 0.0; var g = 0.0
                for (q in cols) { a += v[q]; g += v[q] * res[q] }
                a /= nr; g = g / nr + a * w[j]
                val l1 = lambda * alpha * pen[j]
                val l2 = lambda * (1 - alpha) * pen[j] + ridge
                var wn = when {
                    g > l1 -> (g - l1) / (a + l2)
                    g < -l1 -> (g + l1) / (a + l2)
                    else -> 0.0
                }
                if (nonNegative && wn < 0) wn = 0.0
                val dw = wn - w[j]
                if (dw != 0.0) {
                    for (q in cols) res[q] -= dw
                    w[j] = wn
                    maxChange = max(maxChange, a * dw * dw)
                }
            }
            outerChange = max(outerChange, maxChange)
            if (maxChange < tol) break
        }
        for (q in 0 until nP) eta[q] = b
        for (j in 0 until p) if (w[j] != 0.0) for (q in d.colPatterns[j]) eta[q] += w[j]
        if (outerChange < tol) break
    }
    return LogisticFit(w, b)
}

internal class LassoPath(val chosen: IntArray, val lambda: Double)

/** Walk the penalty down until [k] rules (protected included) have a non-zero weight. */
internal fun lassoToK(
    rr: RuleRows, candidates: IntArray, protect: IntArray, labels: IntArray, k: Int, alpha: Double, nonNegative: Boolean,
): LassoPath {
    if (candidates.size <= k) return LassoPath(candidates, 0.0)
    val d = PatternData(rr, candidates, labels)
    val protectedSet = protect.toHashSet()
    val pen = DoubleArray(candidates.size) { if (candidates[it] in protectedSet) 0.0 else 1.0 }
    // largest useful penalty: gradient at the model with intercept and protected rules only
    val start = fitLogistic(d, 1e6, alpha, pen, 0.0, nonNegative)
    val nr = d.nRows.toDouble()
    val eta = DoubleArray(d.patterns) { start.intercept }
    for (j in candidates.indices) if (start.weights[j] != 0.0) for (q in d.colPatterns[j]) eta[q] += start.weights[j]
    var lambdaMax = 0.0
    for (j in candidates.indices) if (pen[j] > 0) {
        var g = 0.0
        for (q in d.colPatterns[j]) g += d.positives[q] - d.count[q] / (1 + exp(-eta[q]))
        g /= nr
        lambdaMax = max(lambdaMax, if (nonNegative) g else kotlin.math.abs(g))
    }
    lambdaMax = lambdaMax / max(alpha, 1e-3) * 1.0001
    fun nonZero(f: LogisticFit) = candidates.indices.filter { f.weights[it] != 0.0 || pen[it] == 0.0 }
    var fit = start
    var prevFit = start; var prevLambda = lambdaMax
    val steps = 60
    val ratio = Math.pow(1e-4, 1.0 / (steps - 1))
    var lambda = lambdaMax
    for (s in 0 until steps) {
        fit = fitLogistic(d, lambda, alpha, pen, 0.0, nonNegative, start = prevFit)
        val nz = nonZero(fit).size
        if (nz == k) return LassoPath(nonZero(fit).map { candidates[it] }.toIntArray(), lambda)
        if (nz > k) {
            // bisect on log(lambda) between the previous step (<= k) and this one (> k)
            var lo = lambda; var hi = prevLambda; var below = prevFit; var above = fit; var aboveLambda = lambda
            repeat(12) {
                val mid = Math.sqrt(lo * hi)
                val f = fitLogistic(d, mid, alpha, pen, 0.0, nonNegative, start = below)
                val c = nonZero(f).size
                if (c == k) return LassoPath(nonZero(f).map { candidates[it] }.toIntArray(), mid)
                if (c > k) { lo = mid; above = f; aboveLambda = mid } else { hi = mid; below = f }
            }
            // nested rules enter in groups: take the smallest set above K and keep the K most important rules
            // (protected first, then RuleFit importance |w| sqrt(s (1 - s)))
            val nzAbove = nonZero(above)
            val keep = nzAbove.sortedWith(compareBy<Int> { if (pen[it] == 0.0) 0 else 1 }.thenByDescending { j ->
                val sup = rr.support[candidates[j]].toDouble() / nr
                kotlin.math.abs(above.weights[j]) * Math.sqrt(sup * (1 - sup))
            }).take(maxOf(k, nzAbove.count { pen[it] == 0.0 }))
            return LassoPath(keep.map { candidates[it] }.toIntArray(), aboveLambda)
        }
        prevFit = fit; prevLambda = lambda
        lambda *= ratio
    }
    return LassoPath(nonZero(fit).map { candidates[it] }.toIntArray(), prevLambda)
}

internal class Weights(
    val weights: DoubleArray,
    val intercept: Double,
    val converged: Boolean = true,
    val kkt: Double = 0.0,
    val fallback: Boolean = false,
)

/**
 * [fitWeights], then a safety check: if the fitted score ranks the training rows worse than the count score of the same
 * rules by more than [FinalFrontParams.fitFallbackGap] in AUC, the count score is used (all weights 1, intercept 0).
 * Weights in the order of chosen.sorted().
 */
internal fun checkedFit(rr: RuleRows, chosen: IntArray, labels: IntArray, nonNegative: Boolean, params: FinalFrontParams): Weights {
    val fit = fitWeights(rr, chosen, labels, nonNegative, params.fitRidge)
    val cols = chosen.sorted()
    if (cols.isEmpty()) return fit
    val checkStart = System.nanoTime()
    val fitted = DoubleArray(labels.size); val count = DoubleArray(labels.size)
    for ((k, i) in cols.withIndex()) {
        var r = rr.rows[i].nextSetBit(0)
        while (r >= 0) { fitted[r] += fit.weights[k]; count[r] += 1.0; r = rr.rows[i].nextSetBit(r + 1) }
    }
    val aucFitted = AUC.compute(labels, fitted); val aucCount = AUC.compute(labels, count)
    org.jetbrains.bio.qfarm.util.Timings.add("FIT.safety_check", System.nanoTime() - checkStart)
    return if (aucFitted < aucCount - params.fitFallbackGap)
        Weights(DoubleArray(cols.size) { 1.0 }, 0.0, fit.converged, fit.kkt, fallback = true)
    else fit
}

/**
 * Unpenalised (light ridge) logistic refit on the [chosen] rules; weights in the order of chosen.sorted().
 * Coordinate descent gives a start; a projected Newton polish then runs to the optimum (coordinate descent alone can stop
 * early when a rule covers almost every row and moves together with the intercept).
 */
internal fun fitWeights(rr: RuleRows, chosen: IntArray, labels: IntArray, nonNegative: Boolean, ridge: Double = 1e-3): Weights {
    val cols = chosen.sorted().toIntArray()
    if (cols.isEmpty()) return Weights(DoubleArray(0), 0.0)
    val d = org.jetbrains.bio.qfarm.util.Timings.time("FIT.patterns") { PatternData(rr, cols, labels) }
    val start = org.jetbrains.bio.qfarm.util.Timings.time("FIT.coordinate_descent") { fitLogistic(d, 0.0, 1.0, DoubleArray(cols.size), ridge, nonNegative) }
    return org.jetbrains.bio.qfarm.util.Timings.time("FIT.newton") { newtonPolish(d, start, ridge, nonNegative) }
}

/**
 * Projected Newton (Bertsekas 1982) for mean logistic deviance / 2 + ridge |w|^2 / 2 with an unpenalised intercept and,
 * when [nonNegative], w >= 0. Variables at the bound whose gradient points outwards are held; the others take a Newton
 * step (Cholesky of the Hessian on the free set) with projection and Armijo backtracking. Converged when the largest
 * projected-gradient component is below [tol].
 */
internal fun newtonPolish(d: PatternData, start: LogisticFit, ridge: Double, nonNegative: Boolean,
                          maxIter: Int = 100, tol: Double = 1e-9): Weights {
    val p = d.colPatterns.size; val nP = d.patterns; val nr = d.nRows.toDouble()
    val patCols = run {
        val lists = Array(nP) { ArrayList<Int>() }
        for (j in 0 until p) for (q in d.colPatterns[j]) lists[q] += j
        Array(nP) { lists[it].toIntArray() }
    }
    val w = start.weights.copyOf(); var b = start.intercept
    val eta = DoubleArray(nP)
    fun objective(ww: DoubleArray, bb: Double): Double {
        var f = 0.0
        for (q in 0 until nP) {
            var e = bb; for (j in patCols[q]) e += ww[j]
            eta[q] = e
            val sp = if (e > 0) e + ln(1 + exp(-e)) else ln(1 + exp(e))
            f += d.count[q] * sp - d.positives[q] * e
        }
        var r2 = 0.0; for (j in 0 until p) r2 += ww[j] * ww[j]
        return f / nr + 0.5 * ridge * r2
    }
    var f = objective(w, b)
    var kkt = Double.MAX_VALUE
    val g = DoubleArray(p); val v = DoubleArray(nP); val res = DoubleArray(nP)
    for (iter in 0 until maxIter) {
        // eta holds the current point (objective was evaluated last at (w, b))
        var gb = 0.0
        for (q in 0 until nP) {
            val mu = 1.0 / (1.0 + exp(-eta[q]))
            res[q] = d.count[q] * mu - d.positives[q]; v[q] = d.count[q] * mu * (1 - mu); gb += res[q]
        }
        gb /= nr
        for (j in 0 until p) { var s = 0.0; for (q in d.colPatterns[j]) s += res[q]; g[j] = s / nr + ridge * w[j] }
        kkt = kotlin.math.abs(gb)
        for (j in 0 until p) {
            val pg = if (nonNegative && w[j] <= 0.0) minOf(g[j], 0.0) else g[j]
            kkt = max(kkt, kotlin.math.abs(pg))
        }
        if (kkt < tol) break
        // free variables (index p = intercept)
        val free = (0 until p).filter { !(nonNegative && w[it] <= 1e-12 && g[it] > 0) }.toIntArray()
        val m = free.size + 1
        val pos = IntArray(p) { -1 }; for ((k, j) in free.withIndex()) pos[j] = k
        val h = Array(m) { DoubleArray(m) }
        for (q in 0 until nP) {
            val vq = v[q] / nr
            if (vq == 0.0) continue
            val idx = patCols[q].filter { pos[it] >= 0 }.map { pos[it] } + (m - 1)
            for (a in idx) { val row = h[a]; for (c in idx) row[c] += vq }
        }
        for (k in 0 until m - 1) h[k][k] += ridge
        for (k in 0 until m) h[k][k] += 1e-12
        val rhs = DoubleArray(m) { k -> if (k == m - 1) -gb else -g[free[k]] }
        val dir = choleskySolve(h, rhs) ?: break
        var alpha = 1.0; var accepted = false
        val wNew = w.copyOf()
        repeat(40) {
            if (accepted) return@repeat
            for ((k, j) in free.withIndex()) { var x = w[j] + alpha * dir[k]; if (nonNegative && x < 0) x = 0.0; wNew[j] = x }
            val bNew = b + alpha * dir[m - 1]
            var decrease = gb * (bNew - b)
            for (j in free) decrease += g[j] * (wNew[j] - w[j])
            val fNew = objective(wNew, bNew)
            if (fNew <= f + 1e-4 * decrease) {
                for (j in free) w[j] = wNew[j]; b = bNew; f = fNew; accepted = true
            } else alpha *= 0.5
        }
        if (!accepted) { objective(w, b); break }
    }
    return Weights(w, b, converged = kkt < tol * 10, kkt = kkt)
}

/** Solves A x = b for symmetric positive definite A (Cholesky); null if A is not positive definite. */
internal fun choleskySolve(a: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
    val n = b.size
    val l = Array(n) { DoubleArray(n) }
    for (i in 0 until n) for (j in 0..i) {
        var s = a[i][j]
        for (k in 0 until j) s -= l[i][k] * l[j][k]
        if (i == j) { if (s <= 0.0) return null; l[i][i] = kotlin.math.sqrt(s) } else l[i][j] = s / l[j][j]
    }
    val y = DoubleArray(n)
    for (i in 0 until n) { var s = b[i]; for (k in 0 until i) s -= l[i][k] * y[k]; y[i] = s / l[i][i] }
    val x = DoubleArray(n)
    for (i in n - 1 downTo 0) { var s = y[i]; for (k in i + 1 until n) s -= l[k][i] * x[k]; x[i] = s / l[i][i] }
    return x
}

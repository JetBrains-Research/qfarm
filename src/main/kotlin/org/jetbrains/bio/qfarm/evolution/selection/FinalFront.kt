package org.jetbrains.bio.qfarm.evolution.selection

import io.jenetics.Phenotype
import io.jenetics.ext.moea.Vec
import io.jenetics.util.ISeq
import org.jetbrains.bio.qfarm.GLOBAL_ENV
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.evaluation.fronts.computeFrontScores
import org.jetbrains.bio.qfarm.evolution.EvolutionEnvironment
import org.jetbrains.bio.qfarm.evolution.coverage.AcceptedRule
import org.jetbrains.bio.qfarm.evolution.coverage.coveredRows
import org.jetbrains.bio.qfarm.evolution.coverage.frontPredictions
import org.jetbrains.bio.qfarm.params.FinalFrontParams
import org.jetbrains.bio.qfarm.params.RocScore
import org.jetbrains.bio.qfarm.statistics.delong.AUC
import java.util.BitSet
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/*
 * Row scores of a node from its rules (--roc-score): count of covering rules, gain (confidence of the most specific
 * covering rule) or fitted (non-negative logistic weights of the rules). The evolution itself is never changed.
 */

typealias RulePhenotype = Phenotype<AttributeGene, Vec<DoubleArray>>

/** Covered rows, support and positives of every rule of a front. */
class RuleRows(val rows: List<BitSet>, val support: IntArray, val positives: IntArray) {
    val size: Int get() = rows.size

    companion object {
        fun of(front: ISeq<RulePhenotype>, env: EvolutionEnvironment): RuleRows = ofImpl(front, env)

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
            return RuleRows(rows, support, positives)
        }
    }
}

/** Fitted weights of a node's rules (in front order) and the fit status, kept for tree.jsonl. */
data class FinalSelection(
    /** Weight of each rule in the fitted score (score FITTED); null otherwise. */
    val weights: DoubleArray?,
    val intercept: Double?,
    /** Fitted weights: the fit reached the optimum (projected gradient below the tolerance); null without a fit. */
    val fitConverged: Boolean? = null,
    /** Largest projected-gradient component at the end of the fit (0 at the optimum). */
    val fitKkt: Double? = null,
    /** The fitted score ranked the training rows clearly worse than the count score, so the count score is used (all weights 1). */
    val fitFallback: Boolean = false,
    /** Rules of the fit: the node's rules, or with --roc-comp cp / m the parent + child (merged) rules; null without a fit. */
    val fitRules: Int? = null,
) {
    /**
     * The fit of [fitted] (parent + child or merged rules, --roc-comp cp / m) reported for the node's own rules [nodeRules]:
     * each rule gets its weight in that fit, NaN when the merge dropped it; intercept and status are the fit's.
     */
    fun forNodeRules(fitted: ISeq<RulePhenotype>, nodeRules: ISeq<RulePhenotype>): FinalSelection {
        val w = weights ?: return copy(fitRules = fitted.size())
        val index = java.util.IdentityHashMap<RulePhenotype, Int>()
        fitted.forEachIndexed { i, r -> index.putIfAbsent(r, i) }
        return copy(weights = DoubleArray(nodeRules.size()) { i -> index[nodeRules[i]]?.let { w[it] } ?: Double.NaN },
            fitRules = fitted.size())
    }
}

/** The rules of a FULL evolution's front with their fitted weights (score FITTED; no weights otherwise). */
fun selectFinalFront(
    front: ISeq<RulePhenotype>,
    params: FinalFrontParams,
    env: EvolutionEnvironment = GLOBAL_ENV,
): FinalSelection {
    val n = front.size()
    val fit = if (n > 0 && params.score == RocScore.FITTED)
        checkedFit(RuleRows.of(front, env), IntArray(n) { it }, env.datasetWithHeader.labels, params) else null
    return FinalSelection(fit?.weights, fit?.intercept,
        fitConverged = fit?.converged, fitKkt = fit?.kkt, fitFallback = fit?.fallback ?: false,
        fitRules = if (fit != null) n else null)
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
                ?: checkedFit(rr, IntArray(rr.size) { it }, labels, params).weights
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
    val rr = RuleRows(rows, support, positives)
    val w = checkedFit(rr, IntArray(rows.size) { it }, labels, FinalFrontParams(fitRidge = ridge)).weights
    val s = DoubleArray(labels.size)
    for (i in rows.indices) if (w[i] != 0.0) {
        var r = rows[i].nextSetBit(0)
        while (r >= 0) { s[r] += w[i]; r = rows[i].nextSetBit(r + 1) }
    }
    return s
}

/** Confidence of the most specific covering rule, base rate if none (the coverage test's prediction). */
fun gainScores(rr: RuleRows, labels: IntArray): DoubleArray {
    val base = labels.sum().toDouble() / labels.size
    val rules = (0 until rr.size).map { AcceptedRule(rr.rows[it], rr.support[it], rr.positives[it], 1) }
    return frontPredictions(rules, labels.size, base)
}

// =====================================================================================================
// Fitted weights: non-negative logistic regression on the rule indicators (light ridge)
// =====================================================================================================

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
 * Logistic regression on [d] (mean deviance / 2 + ridge w^2 / 2), coordinate descent on IRLS quadratic
 * approximations; the start of [fitWeights].
 */
internal fun fitLogistic(
    d: PatternData, ridge: Double, maxOuter: Int = 50, maxInner: Int = 500, tol: Double = 1e-7,
): LogisticFit {
    val p = d.colPatterns.size
    val nP = d.patterns
    val nr = d.nRows.toDouble()
    val w = DoubleArray(p)
    val ybar = d.positives.sum() / nr
    var b = ln(max(ybar, 1e-9) / max(1 - ybar, 1e-9))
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
                var wn = if (g != 0.0) g / (a + ridge) else 0.0
                if (wn < 0) wn = 0.0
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
internal fun checkedFit(rr: RuleRows, chosen: IntArray, labels: IntArray, params: FinalFrontParams): Weights {
    val fit = fitWeights(rr, chosen, labels, params.fitRidge)
    val cols = chosen.sorted()
    if (cols.isEmpty()) return fit
    val fitted = DoubleArray(labels.size); val count = DoubleArray(labels.size)
    for ((k, i) in cols.withIndex()) {
        var r = rr.rows[i].nextSetBit(0)
        while (r >= 0) { fitted[r] += fit.weights[k]; count[r] += 1.0; r = rr.rows[i].nextSetBit(r + 1) }
    }
    val aucFitted = AUC.compute(labels, fitted); val aucCount = AUC.compute(labels, count)
    return if (aucFitted < aucCount - params.fitFallbackGap)
        Weights(DoubleArray(cols.size) { 1.0 }, 0.0, fit.converged, fit.kkt, fallback = true)
    else fit
}

/**
 * Unpenalised (light ridge) logistic refit on the [chosen] rules; weights in the order of chosen.sorted().
 * Coordinate descent gives a start; a projected Newton polish then runs to the optimum (coordinate descent alone can stop
 * early when a rule covers almost every row and moves together with the intercept).
 */
internal fun fitWeights(rr: RuleRows, chosen: IntArray, labels: IntArray, ridge: Double = 1e-3): Weights {
    val cols = chosen.sorted().toIntArray()
    if (cols.isEmpty()) return Weights(DoubleArray(0), 0.0)
    val d = PatternData(rr, cols, labels)
    val start = fitLogistic(d, ridge)
    return newtonPolish(d, start, ridge)
}

/**
 * Projected Newton (Bertsekas 1982) for mean logistic deviance / 2 + ridge |w|^2 / 2 with an unpenalised intercept and
 * w >= 0. Variables at the bound whose gradient points outwards are held; the others take a Newton
 * step (Cholesky of the Hessian on the free set) with projection and Armijo backtracking. Converged when the largest
 * projected-gradient component is below [tol].
 */
internal fun newtonPolish(d: PatternData, start: LogisticFit, ridge: Double,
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
            val pg = if (w[j] <= 0.0) minOf(g[j], 0.0) else g[j]
            kkt = max(kkt, kotlin.math.abs(pg))
        }
        if (kkt < tol) break
        // free variables (index p = intercept)
        val free = (0 until p).filter { !(w[it] <= 1e-12 && g[it] > 0) }.toIntArray()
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
            for ((k, j) in free.withIndex()) { var x = w[j] + alpha * dir[k]; if (x < 0) x = 0.0; wNew[j] = x }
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

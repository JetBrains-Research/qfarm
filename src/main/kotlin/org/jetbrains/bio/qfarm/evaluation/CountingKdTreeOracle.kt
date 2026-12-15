package org.jetbrains.bio.qfarm.evaluation

import io.jenetics.Genotype
import org.jetbrains.bio.qfarm.core.AttributeGene
import org.jetbrains.bio.qfarm.core.RuleSideChromosome
import org.jetbrains.bio.qfarm.util.DatasetWithHeader
import org.jetbrains.bio.qfarm.util.DiscreteColumnInfo
import java.io.Closeable

data class KdCountResult(
    val support: Int,
    val positiveSupport: Int
) {
    val confidence: Double
        get() = if (support == 0) 0.0 else positiveSupport.toDouble() / support
}

/**
 * Counts of a rule with weighted positives (online epochs of the full evolution): negatives weigh 1,
 * positive row r weighs w[r]. [weightedSupport] = negatives + weighted positives.
 */
data class KdWeightedCountResult(
    val support: Int,
    val positiveSupport: Int,
    val weightedPositives: Double
) {
    val weightedSupport: Double
        get() = (support - positiveSupport) + weightedPositives

    val weightedConfidence: Double
        get() = if (weightedSupport <= 0.0) 0.0 else weightedPositives / weightedSupport
}

class CountingKdTreeOracle(
    points: Array<DoubleArray>,
    private val labels: IntArray,
    val attributes: List<Int>,
    private val globalBounds: Array<DoubleArray>,
    private val discreteInfo: DiscreteColumnInfo,
    private val leafSize: Int = 32
) : Closeable {

    companion object {
        fun fromDataset(
            dataset: DatasetWithHeader,
            attributes: List<Int>,
            globalBounds: Array<DoubleArray>,
            discreteInfo: DiscreteColumnInfo,
            leafSize: Int = 32
        ): CountingKdTreeOracle {

            require(attributes.isNotEmpty()) {
                "attributes must not be empty"
            }

            require(attributes.distinct().size == attributes.size) {
                "attributes must not contain duplicates: $attributes"
            }

            require(dataset.labels.size == dataset.data.size) {
                "dataset.labels.size=${dataset.labels.size} must equal dataset.data.size=${dataset.data.size}. " +
                        "Compute labels before building CountingKdTreeOracle."
            }

            require(leafSize >= 1) {
                "leafSize must be >= 1, got $leafSize"
            }

            val maxAttr = attributes.maxOrNull()
                ?: error("attributes must not be empty")

            require(discreteInfo.isDiscrete.size > maxAttr) {
                "discreteInfo size=${discreteInfo.isDiscrete.size} too small for attributes=$attributes"
            }

            val dims = attributes.size

            val points = Array(dataset.data.size) { rowIndex ->
                val row = dataset.data[rowIndex]
                DoubleArray(dims) { localDim ->
                    val originalAttrIndex = attributes[localDim]
                    val v = row[originalAttrIndex]

                    require(v.isFinite()) {
                        "Row $rowIndex, attribute $originalAttrIndex contains NaN or Infinity: $v"
                    }

                    v
                }
            }

            val labels = IntArray(dataset.labels.size) { i ->
                if (dataset.labels[i] == 1) 1 else 0
            }

            return CountingKdTreeOracle(
                points = points,
                labels = labels,
                attributes = attributes,
                globalBounds = globalBounds,
                discreteInfo = discreteInfo,
                leafSize = leafSize
            ).also { it.source = dataset.data }
        }
    }

    val dims: Int = attributes.size

    /** The dataset rows the tree was built from (by identity); row lists from [listRows] index these rows. */
    var source: List<DoubleArray>? = null
        private set

    /** Row coordinates, needed only while the tree is built (the leaves keep their own copy); dropped afterwards. */
    private var pts: Array<DoubleArray> = points

    private val baseMin: DoubleArray =
        DoubleArray(dims) { localDim ->
            globalBounds[attributes[localDim]][0]
        }

    private val baseMax: DoubleArray =
        DoubleArray(dims) { localDim ->
            globalBounds[attributes[localDim]][1]
        }

    private val queryBuffers: ThreadLocal<Pair<DoubleArray, DoubleArray>> =
        ThreadLocal.withInitial {
            Pair(
                DoubleArray(dims),
                DoubleArray(dims)
            )
        }

    private val localDiscrete: BooleanArray =
        BooleanArray(dims) { localDim ->
            discreteInfo.isDiscrete[attributes[localDim]]
        }

    private val attributeToLocalDim: IntArray = run {
        val maxAttr = attributes.maxOrNull()
            ?: error("attributes must not be empty")

        val map = IntArray(maxAttr + 1) { -1 }

        for ((localDim, originalAttrIndex) in attributes.withIndex()) {
            map[originalAttrIndex] = localDim
        }

        map
    }

    private sealed class Node {
        abstract val minBounds: DoubleArray
        abstract val maxBounds: DoubleArray
        abstract val count: Int
        abstract val positiveCount: Int

        /** Sum of the weights of the node's positive rows; equals positiveCount without weights. */
        var weightedPositives: Double = 0.0
    }

    private class LeafNode(
        val indices: IntArray,
        override val minBounds: DoubleArray,
        override val maxBounds: DoubleArray,
        override val count: Int,
        override val positiveCount: Int,
        /** Coordinates of the leaf's rows, row after row in [indices] order (count x dims), for cache-friendly scans. */
        val coords: DoubleArray,
        /** Label of each row of the leaf, in [indices] order. */
        val positive: BooleanArray
    ) : Node()

    private fun newLeaf(indices: IntArray, minBounds: DoubleArray, maxBounds: DoubleArray, count: Int, positiveCount: Int): LeafNode {
        val coords = DoubleArray(indices.size * dims)
        for (i in indices.indices) pts[indices[i]].copyInto(coords, i * dims, 0, dims)
        return LeafNode(indices, minBounds, maxBounds, count, positiveCount, coords, BooleanArray(indices.size) { labels[indices[it]] == 1 })
    }

    /** Is leaf row [i] inside the query box (closed test lo <= v <= hi). */
    private fun leafRowInside(coords: DoubleArray, i: Int, queryMin: DoubleArray, queryMax: DoubleArray): Boolean {
        val base = i * dims
        for (d in 0 until dims) {
            val v = coords[base + d]
            if (v < queryMin[d] || v > queryMax[d]) return false
        }
        return true
    }

    private class InternalNode(
        val left: Node,
        val right: Node,
        override val minBounds: DoubleArray,
        override val maxBounds: DoubleArray,
        override val count: Int,
        override val positiveCount: Int
    ) : Node()

    private val root: Node? = if (points.isEmpty()) {
        null
    } else {
        val indices = IntArray(points.size) { it }
        build(indices, 0, indices.size, depth = 0)
    }

    /** Weight of every positive row (by dataset row index); null = all positives weigh 1. */
    @Volatile
    private var positiveWeights: DoubleArray? = null

    init {
        root?.let { refreshWeights(it) }
        pts = emptyArray()
    }

    /**
     * Sets the weights of the positive rows used by [evaluateWeighted] (null: every positive weighs 1).
     * Must not be called while an evaluation is running; the epochs set it between two engine runs.
     */
    @Synchronized
    fun setPositiveWeights(weights: DoubleArray?) {
        require(weights == null || weights.size == labels.size) {
            "weights.size=${weights?.size} must equal the number of rows ${labels.size}"
        }
        positiveWeights = weights?.copyOf()
        root?.let { refreshWeights(it) }
    }

    private fun refreshWeights(node: Node): Double {
        val w = positiveWeights
        val sum = when (node) {
            is LeafNode -> {
                var s = 0.0
                for (rowIndex in node.indices) if (labels[rowIndex] == 1) s += w?.get(rowIndex) ?: 1.0
                s
            }
            is InternalNode -> refreshWeights(node.left) + refreshWeights(node.right)
        }
        node.weightedPositives = sum
        return sum
    }

    private fun fillQueryBounds(
        genotype: Genotype<AttributeGene>,
        min: DoubleArray,
        max: DoubleArray
    ): Boolean {
        baseMin.copyInto(min)
        baseMax.copyInto(max)

        var hasActiveGene = false
        val lhs = genotype[0] as RuleSideChromosome

        for (i in 0 until lhs.length()) {
            val g = lhs[i]

            if (!g.isDefault) {
                hasActiveGene = true

                val localDim = localDimensionOfFast(g.attributeIndex)

                min[localDim] = g.lowerBound
                max[localDim] = g.upperBound

                if (min[localDim] > max[localDim]) {
                    return false
                }
            }
        }

        return hasActiveGene
    }

    private fun countSupportOnly(
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): Int {
        val rootNode = root ?: return 0
        var support = 0
        val stack = walkStacks.get()
        var top = 0
        stack[top++] = rootNode
        while (top > 0) {                                   // depth first, left before right (as the recursion)
            val node = stack[--top]!!
            if (!intersects(node.minBounds, node.maxBounds, queryMin, queryMax)) continue
            if (containedBy(node.minBounds, node.maxBounds, queryMin, queryMax)) { support += node.count; continue }
            when (node) {
                is LeafNode -> {
                    val c = node.coords
                    for (i in 0 until node.count) if (leafRowInside(c, i, queryMin, queryMax)) support++
                }
                is InternalNode -> { stack[top++] = node.right; stack[top++] = node.left }
            }
        }
        return support
    }

    /**
     * Sets in [out] the rows covered by the rule, with every bound widened by [widen] (closed test lo - widen <= v <=
     * hi + widen on the rule's attributes only, the same test as the row scan in coveredRows). Separate from the
     * counting calls, which are unchanged. Returns false, without touching [out], if a rule attribute is not in the tree.
     */
    fun listRows(genotype: Genotype<AttributeGene>, widen: Double, out: java.util.BitSet): Boolean {
        val min = DoubleArray(dims) { Double.NEGATIVE_INFINITY }
        val max = DoubleArray(dims) { Double.POSITIVE_INFINITY }
        val lhs = genotype[0] as RuleSideChromosome
        for (i in 0 until lhs.length()) {
            val g = lhs[i]
            if (g.isDefault) continue
            val a = g.attributeIndex
            val d = if (a >= 0 && a < attributeToLocalDim.size) attributeToLocalDim[a] else -1
            if (d < 0) return false
            val lo = g.lowerBound - widen
            val hi = g.upperBound + widen
            if (lo > min[d]) min[d] = lo                    // two conditions on one attribute: both must hold
            if (hi < max[d]) max[d] = hi
        }
        val rootNode = root ?: return true
        val stack = walkStacks.get()
        var top = 0
        stack[top++] = rootNode
        while (top > 0) {
            val node = stack[--top]!!
            if (!intersects(node.minBounds, node.maxBounds, min, max)) continue
            if (containedBy(node.minBounds, node.maxBounds, min, max)) { addAllRows(node, out); continue }
            when (node) {
                is LeafNode -> {
                    val c = node.coords
                    for (i in 0 until node.count) if (leafRowInside(c, i, min, max)) out.set(node.indices[i])
                }
                is InternalNode -> { stack[top++] = node.right; stack[top++] = node.left }
            }
        }
        return true
    }

    private fun addAllRows(node: Node, out: java.util.BitSet) {
        when (node) {
            is LeafNode -> for (r in node.indices) out.set(r)
            is InternalNode -> { addAllRows(node.left, out); addAllRows(node.right, out) }
        }
    }

    fun evaluate(genotype: Genotype<AttributeGene>): KdCountResult {
        val (min, max) = queryBuffers.get()

        val hasActiveGene = fillQueryBounds(
            genotype = genotype,
            min = min,
            max = max
        )

        if (!hasActiveGene) {
            return KdCountResult(
                support = 0,
                positiveSupport = 0
            )
        }

        return countRange(min, max)
    }

    /** Counts of the rule with weighted positives (see [setPositiveWeights]). */
    fun evaluateWeighted(genotype: Genotype<AttributeGene>): KdWeightedCountResult {
        val (min, max) = queryBuffers.get()
        if (!fillQueryBounds(genotype = genotype, min = min, max = max)) {
            return KdWeightedCountResult(0, 0, 0.0)
        }
        return countRangeWeighted(min, max)
    }

    fun countRangeWeighted(
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): KdWeightedCountResult {
        val rootNode = root ?: return KdWeightedCountResult(0, 0, 0.0)
        val w = positiveWeights

        var support = 0
        var positiveSupport = 0
        var weighted = 0.0
        val stack = walkStacks.get()
        var top = 0
        stack[top++] = rootNode
        while (top > 0) {                                   // depth first, left before right: same summation order as the recursion
            val node = stack[--top]!!
            if (!intersects(node.minBounds, node.maxBounds, queryMin, queryMax)) continue
            if (containedBy(node.minBounds, node.maxBounds, queryMin, queryMax)) {
                support += node.count
                positiveSupport += node.positiveCount
                weighted += node.weightedPositives
                continue
            }
            when (node) {
                is LeafNode -> {
                    val c = node.coords; val pos = node.positive; val idx = node.indices
                    for (i in 0 until node.count) {
                        if (leafRowInside(c, i, queryMin, queryMax)) {
                            support++
                            if (pos[i]) {
                                positiveSupport++
                                weighted += w?.get(idx[i]) ?: 1.0
                            }
                        }
                    }
                }
                is InternalNode -> { stack[top++] = node.right; stack[top++] = node.left }
            }
        }
        return KdWeightedCountResult(support, positiveSupport, weighted)
    }

    fun supportOf(genotype: Genotype<AttributeGene>): Int {
        val (min, max) = queryBuffers.get()

        val hasActiveGene = fillQueryBounds(
            genotype = genotype,
            min = min,
            max = max
        )

        if (!hasActiveGene) {
            return 0
        }

        return countSupportOnly(min, max)
    }

    /**
     * Whether [supportOf] of the rule lies in [lo]..[hi], decided as early as possible; always the same answer as the
     * exact count. The walk keeps two bounds on the support: covered rows found so far (lower bound) and all rows minus
     * the rows proven outside the rule (upper bound). A tree part fully inside the rule adds its rows to the first, a
     * part not touching it to the second, both in one step. The walk stops as soon as the bounds decide: pass when
     * lower >= lo and upper <= hi, fail when lower > hi or upper < lo.
     */
    fun supportWithin(genotype: Genotype<AttributeGene>, lo: Int, hi: Int): Boolean {
        val (min, max) = queryBuffers.get()
        if (!fillQueryBounds(genotype = genotype, min = min, max = max)) return 0 in lo..hi
        return supportWithinBox(min, max, lo, hi)
    }

    /** [supportWithin] for a query box (also used by tests). */
    fun supportWithinBox(queryMin: DoubleArray, queryMax: DoubleArray, lo: Int, hi: Int): Boolean {
        val rootNode = root ?: return 0 in lo..hi
        if (lo > hi) return false
        val total = rootNode.count
        var covered = 0                                   // lower bound of the support
        var uncovered = 0                                 // total - uncovered = upper bound
        val stack = walkStacks.get()
        var top = 0
        stack[top++] = rootNode
        while (top > 0) {
            if (covered >= lo && total - uncovered <= hi) return true
            if (covered > hi || total - uncovered < lo) return false
            val node = stack[--top]!!
            if (!intersects(node.minBounds, node.maxBounds, queryMin, queryMax)) { uncovered += node.count; continue }
            if (containedBy(node.minBounds, node.maxBounds, queryMin, queryMax)) { covered += node.count; continue }
            when (node) {
                is LeafNode -> {
                    val c = node.coords
                    for (i in 0 until node.count) {
                        if (leafRowInside(c, i, queryMin, queryMax)) {
                            covered++
                            if (covered > hi) return false
                            if (covered >= lo && total - uncovered <= hi) return true
                        } else {
                            uncovered++
                            if (total - uncovered < lo) return false
                            if (covered >= lo && total - uncovered <= hi) return true
                        }
                    }
                }
                is InternalNode -> {
                    stack[top++] = node.right
                    stack[top++] = node.left
                }
            }
        }
        return covered in lo..hi                          // walk finished: covered is the exact support
    }

    /** Per-thread stack for [supportWithinBox]; a depth-first walk holds at most depth + 1 nodes. */
    private val walkStacks: ThreadLocal<Array<Node?>> = ThreadLocal.withInitial { arrayOfNulls<Node>(treeDepth(root) + 2) }

    private fun treeDepth(node: Node?): Int = when (node) {
        null, is LeafNode -> 1
        is InternalNode -> 1 + maxOf(treeDepth(node.left), treeDepth(node.right))
    }

    // test purpose only
    fun supportRange(
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): Int {
        return countSupportOnly(queryMin, queryMax)
    }

    fun countRange(
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): KdCountResult {
        val rootNode = root ?: return KdCountResult(0, 0)

        var support = 0
        var positiveSupport = 0
        val stack = walkStacks.get()
        var top = 0
        stack[top++] = rootNode
        while (top > 0) {                                   // depth first, left before right (as the recursion)
            val node = stack[--top]!!
            if (!intersects(node.minBounds, node.maxBounds, queryMin, queryMax)) continue
            if (containedBy(node.minBounds, node.maxBounds, queryMin, queryMax)) {
                support += node.count
                positiveSupport += node.positiveCount
                continue
            }
            when (node) {
                is LeafNode -> {
                    val c = node.coords; val pos = node.positive
                    for (i in 0 until node.count) {
                        if (leafRowInside(c, i, queryMin, queryMax)) {
                            support++
                            if (pos[i]) positiveSupport++
                        }
                    }
                }
                is InternalNode -> { stack[top++] = node.right; stack[top++] = node.left }
            }
        }
        return KdCountResult(support, positiveSupport)
    }

    private fun chooseDiscreteSplitBoundary(
        indices: IntArray,
        from: Int,
        to: Int,
        dim: Int
    ): Int {
        val idealMid = (from + to) ushr 1

        val leftAtMid = pts[indices[idealMid - 1]][dim]
        val rightAtMid = pts[indices[idealMid]][dim]

        if (leftAtMid != rightAtMid) {
            return idealMid
        }

        var bestSplit = -1
        var bestDistance = Int.MAX_VALUE

        for (i in from + 1 until to) {
            val left = pts[indices[i - 1]][dim]
            val right = pts[indices[i]][dim]

            if (left != right) {
                val distance = kotlin.math.abs(i - idealMid)

                if (distance < bestDistance) {
                    bestDistance = distance
                    bestSplit = i
                }
            }
        }

        return if (bestSplit >= 0) bestSplit else idealMid
    }

    private fun build(
        indices: IntArray,
        from: Int,
        to: Int,
        depth: Int
    ): Node {

        require(from < to) {
            "Invalid build range: from=$from to=$to"
        }

        val count = to - from

        val minBounds = DoubleArray(dims) { Double.POSITIVE_INFINITY }
        val maxBounds = DoubleArray(dims) { Double.NEGATIVE_INFINITY }

        var positiveCount = 0

        for (i in from until to) {
            val rowIndex = indices[i]
            val p = pts[rowIndex]

            for (d in 0 until dims) {
                val v = p[d]
                if (v < minBounds[d]) minBounds[d] = v
                if (v > maxBounds[d]) maxBounds[d] = v
            }

            if (labels[rowIndex] == 1) {
                positiveCount++
            }
        }

        if (count <= leafSize) {
            return newLeaf(
                indices = indices.copyOfRange(from, to),
                minBounds = minBounds,
                maxBounds = maxBounds,
                count = count,
                positiveCount = positiveCount
            )
        }

        val splitDim = cyclicSplitDimension(
            minBounds = minBounds,
            maxBounds = maxBounds,
            depth = depth
        )

        if (splitDim < 0) {
            return newLeaf(
                indices = indices.copyOfRange(from, to),
                minBounds = minBounds,
                maxBounds = maxBounds,
                count = count,
                positiveCount = positiveCount
            )
        }

        indices.sortRangeByCoordinate(
            from = from,
            to = to,
            dim = splitDim,
            points = pts
        )

        val mid =
            if (localDiscrete[splitDim]) {
                chooseDiscreteSplitBoundary(
                    indices = indices,
                    from = from,
                    to = to,
                    dim = splitDim
                )
            } else {
                (from + to) ushr 1
            }

        val left = build(indices, from, mid, depth + 1)
        val right = build(indices, mid, to, depth + 1)

        return InternalNode(
            left = left,
            right = right,
            minBounds = minBounds,
            maxBounds = maxBounds,
            count = count,
            positiveCount = positiveCount
        )
    }

    private fun cyclicSplitDimension(
        minBounds: DoubleArray,
        maxBounds: DoubleArray,
        depth: Int
    ): Int {
        var d = depth % dims

        repeat(dims) {
            if (maxBounds[d] > minBounds[d]) {
                return d
            }

            d++
            if (d == dims) d = 0
        }

        return -1
    }

    private fun intersects(
        nodeMin: DoubleArray,
        nodeMax: DoubleArray,
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): Boolean {
        for (d in 0 until dims) {
            if (nodeMax[d] < queryMin[d] || nodeMin[d] > queryMax[d]) {
                return false
            }
        }

        return true
    }

    private fun containedBy(
        nodeMin: DoubleArray,
        nodeMax: DoubleArray,
        queryMin: DoubleArray,
        queryMax: DoubleArray
    ): Boolean {
        for (d in 0 until dims) {
            if (nodeMin[d] < queryMin[d] || nodeMax[d] > queryMax[d]) {
                return false
            }
        }

        return true
    }

    private fun localDimensionOfFast(attributeIndex: Int): Int {
        return attributeToLocalDim[attributeIndex]
    }

    override fun close() {
        // Nothing to close. Kept for same .use { } pattern as Lucene/TinSpin.
    }
}

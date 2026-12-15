package org.jetbrains.bio.qfarm.analyze

import kotlin.math.sqrt

/**
 * Agglomerative clustering in the scipy.cluster.hierarchy conventions:
 * row i of [merges] joins clusters left/right (ids < n are points, n + i is the cluster of row i).
 */
class Linkage(val n: Int, val left: IntArray, val right: IntArray, val height: DoubleArray, val size: IntArray) {

    /** Leaf order of the dendrogram (scipy leaves_list): pre-order, left child first. */
    fun leaves(): IntArray {
        if (n == 1) return intArrayOf(0)
        val out = ArrayList<Int>(n)
        val stack = ArrayDeque<Int>().apply { addLast(2 * n - 2) }
        while (stack.isNotEmpty()) {
            val c = stack.removeLast()
            if (c < n) out += c else {
                stack.addLast(right[c - n])
                stack.addLast(left[c - n])
            }
        }
        return out.toIntArray()
    }

    /**
     * scipy fcluster(Z, k, "maxclust"): the lowest height cut giving at most k clusters.
     * Ids follow scipy's traversal: a merged cluster is numbered when its subtree is entered,
     * a singleton leaf after its sibling subtree has been explored.
     */
    fun cut(k: Int): IntArray {
        if (k >= n) return IntArray(n) { it + 1 }      // all singletons, numbered by point (as scipy)
        val cutoff = cutoffFor(k)
        val labels = IntArray(n)
        var next = 0
        fun assign(root: Int, id: Int) {
            val stack = ArrayDeque<Int>().apply { addLast(root) }
            while (stack.isNotEmpty()) {
                val c = stack.removeLast()
                if (c < n) labels[c] = id else {
                    stack.addLast(left[c - n])
                    stack.addLast(right[c - n])
                }
            }
        }
        // iterative post-order over internal nodes above the cutoff; negative entries = "children done"
        val stack = ArrayDeque<Int>().apply { addLast(2 * n - 2) }
        while (stack.isNotEmpty()) {
            val c = stack.removeLast()
            if (c < 0) {
                val node = -c - 1
                for (ch in intArrayOf(left[node - n], right[node - n])) if (ch < n) labels[ch] = ++next
                continue
            }
            if (height[c - n] <= cutoff) {
                assign(c, ++next)
                continue
            }
            stack.addLast(-c - 1)
            if (right[c - n] >= n) stack.addLast(right[c - n])
            if (left[c - n] >= n) stack.addLast(left[c - n])
        }
        return labels
    }

    /** The first height t (ascending) with n - #(heights <= t) <= k; the same choice as counting all heights for each t. */
    private fun cutoffFor(k: Int): Double {
        val sorted = height.sorted().toDoubleArray()
        val ok = sorted.count { !it.isNaN() }                 // NaN sorts last and is <= nothing
        for (t in sorted) {
            var atMost = 0
            if (!t.isNaN()) {                                  // #(heights <= t): the sorted non-NaN prefix where <= t holds
                var lo = 0
                var hi = ok
                while (lo < hi) { val mid = (lo + hi) ushr 1; if (sorted[mid] <= t) lo = mid + 1 else hi = mid }
                atMost = lo
            }
            if (n - atMost <= k) return t
        }
        throw NoSuchElementException("Collection contains no element matching the predicate.")
    }

    /** Cophenetic distance for every pair (i < j), in condensed order. */
    fun cophenetic(): DoubleArray {
        val members = ArrayList<IntArray>(2 * n - 1)
        for (i in 0 until n) members += intArrayOf(i)
        val c = Array(n) { DoubleArray(n) }
        for (i in 0 until n - 1) {
            val a = members[left[i]]
            val b = members[right[i]]
            for (x in a) for (y in b) {
                c[x][y] = height[i]
                c[y][x] = height[i]
            }
            members += a + b
        }
        return condensed(c)
    }

    /** Segments of a scipy-style dendrogram: leaf k sits at 5 + 10 * (position of k in leaves()). */
    fun dendrogramSegments(): List<DoubleArray> {
        val pos = DoubleArray(2 * n - 1)
        val h = DoubleArray(2 * n - 1)
        leaves().forEachIndexed { p, leaf -> pos[leaf] = 5.0 + 10.0 * p }
        val segs = ArrayList<DoubleArray>()          // (h1, p1, h2, p2)
        for (i in 0 until n - 1) {
            val l = left[i]
            val r = right[i]
            pos[n + i] = (pos[l] + pos[r]) / 2
            h[n + i] = height[i]
            segs += doubleArrayOf(h[l], pos[l], height[i], pos[l])
            segs += doubleArrayOf(h[r], pos[r], height[i], pos[r])
            segs += doubleArrayOf(height[i], pos[l], height[i], pos[r])
        }
        return segs
    }
}

fun condensed(d: Array<DoubleArray>): DoubleArray {
    val n = d.size
    val out = DoubleArray(n * (n - 1) / 2)
    var k = 0
    for (i in 0 until n) for (j in i + 1 until n) out[k++] = d[i][j]
    return out
}

/**
 * Port of scipy's nearest-neighbour-chain linkage ("ward" or "average") on a full distance matrix,
 * including the final stable sort by height and the union-find relabelling.
 */
fun linkage(d: Array<DoubleArray>, method: String): Linkage = linkage(DistMatrix.of(d), method, inPlace = true)

/** [linkage] on a half-stored matrix; with [inPlace] the matrix is used as the working copy (and overwritten). */
fun linkage(d: DistMatrix, method: String, inPlace: Boolean = false): Linkage {
    val n = d.n
    require(method == "ward" || method == "average") { "Unsupported linkage '$method' (use ward or average)" }
    val dist = if (inPlace) d else d.copy()
    val size = IntArray(n) { 1 }
    val rx = IntArray(n - 1)
    val ry = IntArray(n - 1)
    val rh = DoubleArray(n - 1)
    val chain = IntArray(n)
    var chainLen = 0

    for (k in 0 until n - 1) {
        if (chainLen == 0) {
            chain[chainLen++] = (0 until n).first { size[it] > 0 }
        }
        var x: Int
        var y = -1
        var currentMin: Double
        while (true) {
            x = chain[chainLen - 1]
            if (chainLen > 1) {
                y = chain[chainLen - 2]
                currentMin = dist[x, y]
            } else currentMin = Double.POSITIVE_INFINITY
            // walk row x of the half matrix by position (same values and order as dist[x, i] for i = 0 until n)
            var p = dist.firstPos(x)
            for (i in 0 until n) {
                val pi = p
                if (i < x) p += n - i - 2 else if (i == x) { p = if (x + 1 < n) dist.pos(x, x + 1) else 0; continue } else p++
                if (size[i] == 0) continue
                val dxi = dist.at(pi)
                if (dxi < currentMin) {
                    currentMin = dxi
                    y = i
                }
            }
            if (chainLen > 1 && y == chain[chainLen - 2]) break
            chain[chainLen++] = y
        }
        chainLen -= 2
        if (x > y) x = y.also { y = x }
        val nx = size[x]
        val ny = size[y]
        rx[k] = x
        ry[k] = y
        rh[k] = currentMin
        size[x] = 0
        size[y] = nx + ny
        // rows x and y walked by position (same as dist[i, x] and dist[i, y])
        var px = dist.firstPos(x)
        var py = dist.firstPos(y)
        for (i in 0 until n) {
            val pix = px
            val piy = py
            if (i < x) px += n - i - 2 else if (i == x) px = if (x + 1 < n) dist.pos(x, x + 1) else 0 else px++
            if (i < y) py += n - i - 2 else if (i == y) py = if (y + 1 < n) dist.pos(y, y + 1) else 0 else py++
            val ni = size[i]
            if (ni == 0 || i == y || i == x) continue
            val dix = dist.at(pix)
            val diy = dist.at(piy)
            val v = if (method == "average") {
                (nx * dix + ny * diy) / (nx + ny)
            } else {
                val t = 1.0 / (nx + ny + ni)
                sqrt((ni + nx) * t * dix * dix + (ni + ny) * t * diy * diy -
                        ni * t * currentMin * currentMin)
            }
            dist.put(piy, v)
        }
    }

    // stable sort by height, then relabel with union-find (scipy label())
    val order = (0 until n - 1).sortedBy { rh[it] }
    val parent = IntArray(2 * n - 1) { it }
    val sz = IntArray(2 * n - 1) { 1 }
    fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) r = parent[r]
        return r
    }
    val left = IntArray(n - 1)
    val right = IntArray(n - 1)
    val height = DoubleArray(n - 1)
    val csize = IntArray(n - 1)
    for ((i, o) in order.withIndex()) {
        val a = find(rx[o])
        val b = find(ry[o])
        left[i] = minOf(a, b)
        right[i] = maxOf(a, b)
        height[i] = rh[o]
        parent[a] = n + i
        parent[b] = n + i
        sz[n + i] = sz[a] + sz[b]
        csize[i] = sz[n + i]
    }
    return Linkage(n, left, right, height, csize)
}

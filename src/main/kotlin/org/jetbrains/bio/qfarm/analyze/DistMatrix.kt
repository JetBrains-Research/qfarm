package org.jetbrains.bio.qfarm.analyze

import kotlin.math.sqrt

/**
 * Symmetric distance matrix with a zero diagonal. Only the pairs i < j are stored (condensed, row by row), so it
 * takes half the memory of a full matrix. Values are doubles, or floats with [DistMatrix.ofSize] `float = true`
 * (half again, rounded to about 7 significant digits).
 */
abstract class DistMatrix(val n: Int) {
    abstract operator fun get(i: Int, j: Int): Double
    abstract operator fun set(i: Int, j: Int, v: Double)
    abstract val isFloat: Boolean

    /** Position of the pair (i, j), i != j, in the condensed storage. */
    /** Stored value at condensed position [p] (see [pos]); used by linkage to walk a row without index arithmetic. */
    abstract fun at(p: Int): Double
    abstract fun put(p: Int, v: Double)

    /**
     * Position of (0, x) for x > 0. Walking i upwards along "row" x: for i < x the next position is
     * p + (n - i - 2); at i == x jump to [pos] (x, x + 1); for i > x the next position is p + 1.
     */
    fun firstPos(x: Int): Int = x - 1

    fun pos(i: Int, j: Int): Int {
        val a = if (i < j) i else j
        val b = if (i < j) j else i
        return (a.toLong() * (2L * n - a - 1) / 2 + (b - a - 1)).toInt()
    }

    /** A copy holding only the points [idx] (in that order), stored the same way. */
    fun sub(idx: IntArray): DistMatrix {
        val m = ofSize(idx.size, isFloat)
        for (i in idx.indices) for (j in i + 1 until idx.size) m[i, j] = this[idx[i], idx[j]]
        return m
    }

    abstract fun copy(): DistMatrix

    private class Doubles(n: Int, val v: DoubleArray) : DistMatrix(n) {
        override val isFloat get() = false
        override fun get(i: Int, j: Int) = if (i == j) 0.0 else v[pos(i, j)]
        override fun set(i: Int, j: Int, v: Double) { this.v[pos(i, j)] = v }
        override fun copy(): DistMatrix = Doubles(n, v.copyOf())
        override fun at(p: Int) = v[p]
        override fun put(p: Int, v: Double) { this.v[p] = v }
    }

    private class Floats(n: Int, val v: FloatArray) : DistMatrix(n) {
        override val isFloat get() = true
        override fun get(i: Int, j: Int) = if (i == j) 0.0 else v[pos(i, j)].toDouble()
        override fun set(i: Int, j: Int, v: Double) { this.v[pos(i, j)] = v.toFloat() }
        override fun copy(): DistMatrix = Floats(n, v.copyOf())
        override fun at(p: Int) = v[p].toDouble()
        override fun put(p: Int, v: Double) { this.v[p] = v.toFloat() }
    }

    companion object {
        /** Largest number of points whose pairs fit in one array. */
        const val MAX_POINTS = 65_000

        /** Bytes of one matrix of [n] points. */
        fun bytes(n: Int, float: Boolean): Long = n.toLong() * (n - 1) / 2 * (if (float) 4 else 8)

        fun ofSize(n: Int, float: Boolean = false): DistMatrix {
            require(n <= MAX_POINTS) { "Too many points for a distance matrix: $n (at most $MAX_POINTS)" }
            val size = (n.toLong() * (n - 1) / 2).toInt()
            return if (float) Floats(n, FloatArray(size)) else Doubles(n, DoubleArray(size))
        }

        /** The pairs i < j of a full symmetric matrix. */
        fun of(d: Array<DoubleArray>): DistMatrix {
            val m = ofSize(d.size)
            for (i in d.indices) for (j in i + 1 until d.size) m[i, j] = d[i][j]
            return m
        }

        /** Euclidean distances between the rows of [z] (same arithmetic as [euclid]). */
        fun euclid(z: Array<DoubleArray>, float: Boolean = false): DistMatrix {
            val m = ofSize(z.size, float)
            for (i in z.indices) for (j in i + 1 until z.size) {
                var s = 0.0
                for (c in z[i].indices) {
                    val d = z[i][c] - z[j][c]
                    s += d * d
                }
                m[i, j] = sqrt(s)
            }
            return m
        }
    }
}

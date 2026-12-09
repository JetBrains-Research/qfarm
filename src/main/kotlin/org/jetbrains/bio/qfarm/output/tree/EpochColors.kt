package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.params.MultimodalityMode
import org.jetbrains.bio.qfarm.params.multimodalityParams
import kotlin.math.roundToInt

/**
 * Colours of the coverage bars by online epoch (multimodality EPOCHS only; other runs keep plain bars).
 *
 * Each bin of a bar takes the colour of the epoch whose rules cover it; a bin covered by the rules of
 * several epochs takes the mix of their colours, weighted by each epoch's share of the bin's coverage
 * (epoch 1 blue + epoch 2 red = purple). Text files get 256-colour ANSI codes (readable with cat or
 * less -R), the tree SVG gets the exact colours.
 */
object EpochColors {
    /** Colour of epoch e at index e - 1; epochs beyond the list reuse it from the start. */
    private val RGB = listOf(
        intArrayOf(0, 135, 255),   // 1 blue
        intArrayOf(215, 0, 0),     // 2 red
        intArrayOf(0, 175, 0),     // 3 green
        intArrayOf(255, 175, 0),   // 4 orange
        intArrayOf(175, 0, 215),   // 5 violet
        intArrayOf(0, 175, 175),   // 6 teal
    )
    private val NAMES = listOf("blue", "red", "green", "orange", "violet", "teal")
    private const val RESET = "\u001B[0m"

    /** Bars are coloured only when online epochs are on. */
    val active: Boolean get() = multimodalityParams.mode == MultimodalityMode.EPOCHS

    private fun rgbOf(epoch: Int) = RGB[(epoch - 1).mod(RGB.size)]

    /** Share-weighted mix of the epoch colours; null for an empty bin. */
    fun mix(shares: DoubleArray): IntArray? {
        val t = shares.sum()
        if (t <= 0.0) return null
        val out = DoubleArray(3)
        for (e in shares.indices) if (shares[e] > 0) {
            val c = rgbOf(e + 1)
            for (k in 0..2) out[k] += shares[e] / t * c[k]
        }
        return IntArray(3) { out[it].roundToInt().coerceIn(0, 255) }
    }

    /** Nearest colour of the xterm 256-colour palette (6x6x6 cube or grey ramp). */
    fun xterm256(rgb: IntArray): Int {
        val levels = intArrayOf(0, 95, 135, 175, 215, 255)
        fun nearest(v: Int) = levels.indices.minBy { kotlin.math.abs(levels[it] - v) }
        val (r, g, b) = Triple(nearest(rgb[0]), nearest(rgb[1]), nearest(rgb[2]))
        val cube = 16 + 36 * r + 6 * g + b
        val cubeRgb = intArrayOf(levels[r], levels[g], levels[b])
        val grey = ((rgb.average() - 8) / 10).roundToInt().coerceIn(0, 23)
        val greyV = 8 + 10 * grey
        fun d(c: IntArray) = (0..2).sumOf { (c[it] - rgb[it]) * (c[it] - rgb[it]) }
        return if (d(intArrayOf(greyV, greyV, greyV)) < d(cubeRgb)) 232 + grey else cube
    }

    fun ansi(rgb: IntArray) = "\u001B[38;5;${xterm256(rgb)}m"

    fun hex(rgb: IntArray) = "#%02x%02x%02x".format(rgb[0], rgb[1], rgb[2])

    /**
     * Runs of equal colour of the bar "|...|": (text, colour or null). The frame and empty bins carry no
     * colour; [shares] holds one entry per bin.
     */
    fun runs(bar: String, shares: List<DoubleArray>): List<Pair<String, IntArray?>> {
        val inner = bar.removePrefix("|").removeSuffix("|")
        if (inner.length != shares.size) return listOf(bar to null)
        val out = mutableListOf<Pair<String, IntArray?>>("|" to null)
        for ((i, ch) in inner.withIndex()) {
            val c = if (ch == ' ') null else mix(shares[i])
            val last = out.last()
            val same = if (last.second == null || c == null) last.second == null && c == null else last.second!!.contentEquals(c)
            if (same) out[out.lastIndex] = (last.first + ch) to c else out += ch.toString() to c
        }
        out += "|" to null
        return out
    }

    /** The bar with ANSI colours. */
    fun ansiBar(bar: String, shares: List<DoubleArray>): String {
        // neighbouring bins that map to the same terminal colour share one code
        val merged = mutableListOf<Pair<String, Int?>>()
        for ((t, c) in runs(bar, shares)) {
            val code = c?.let { xterm256(it) }
            if (merged.isNotEmpty() && merged.last().second == code) merged[merged.lastIndex] = (merged.last().first + t) to code
            else merged += t to code
        }
        return merged.joinToString("") { (t, code) -> if (code == null) t else "\u001B[38;5;${code}m$t$RESET" }
    }

    /**
     * [label] ("attr:" line, then its bar line) with the bars coloured from [labelEpochs]; the label as it
     * is when there are no shares.
     */
    fun colorLabel(label: String?, labelEpochs: Map<String, List<DoubleArray>>?): String? {
        if (label == null || labelEpochs == null) return label
        val lines = label.lines()
        return lines.mapIndexed { i, line ->
            val attr = lines.getOrNull(i - 1)?.trim()?.takeIf { it.endsWith(":") }?.removeSuffix(":")
            val shares = attr?.let { labelEpochs[it] }
            if (shares != null && line.trim().startsWith("|")) ansiBar(line.trim(), shares) else line
        }.joinToString("\n")
    }

    /** Legend for the top of the text outputs. */
    fun legend(maxEpochs: Int = multimodalityParams.maxEpochs): String = buildString {
        append("Bar colours = online epoch of the rules covering each bin: ")
        append((1..maxEpochs).joinToString("  ") { e -> "${ansi(rgbOf(e))}█$RESET epoch $e (${NAMES[(e - 1).mod(NAMES.size)]})" })
        append(".  A bin covered by several epochs mixes their colours by share, e.g. ")
        append("${ansi(mix(doubleArrayOf(0.5, 0.5))!!)}█$RESET epoch 1 + 2 half and half")
        append(", ${ansi(mix(doubleArrayOf(0.8, 0.2))!!)}█$RESET mostly epoch 1")
        append(", ${ansi(mix(doubleArrayOf(0.2, 0.8))!!)}█$RESET mostly epoch 2.")
    }

    /** Legend entries (text, hex colour) for the tree SVG. */
    fun legendHex(maxEpochs: Int = multimodalityParams.maxEpochs): List<Pair<String, String>> =
        (1..maxEpochs).map { e -> "epoch $e" to hex(rgbOf(e)) } + listOf("epoch 1 + 2" to hex(mix(doubleArrayOf(0.5, 0.5))!!))
}

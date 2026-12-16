package org.jetbrains.bio.qfarm.visualization

import org.jetbrains.bio.qfarm.OUTPUT
import org.jetbrains.bio.qfarm.columnNames
import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.YELLOW
import org.jetbrains.letsPlot.core.util.PlotHtmlExport
import org.jetbrains.letsPlot.core.util.PlotHtmlHelper.scriptUrl
import org.jetbrains.letsPlot.export.VersionChecker
import org.jetbrains.letsPlot.intern.Plot
import org.jetbrains.letsPlot.intern.toSpec
import java.io.File

const val PLOT_WIDTH = 800
const val PLOT_HEIGHT = 650

object FrontStore {
    private fun dir(): File = OUTPUT.frontPlotsDir

    // keys are bounded by nodeKeyOf (<= MAX_PLAIN_KEY_BYTES), so the cut only guards the 255-byte file-name limit
    private fun safeName(s: String) =
        s.replace(Regex("""[^\w\-.]+"""), "_").take(240)

    fun saveAndUrl(plot: Plot, titleHint: String): String? = try {
        val base = safeName(titleHint)
        val out = File(dir(), "$base.html").canonicalFile
        out.parentFile.mkdirs()
        out.writeText(plotPage(plot))
        out.toURI().toString()

    } catch (t: Throwable) {
        println("${YELLOW}[⚠️ Failed to save front plot: ${t.message}]${RESET}")
        null
    }
}

/**
 * The page that `ggsave` writes for a plot, without its iframe wrapper. `ggsave` escapes the whole page into the
 * `srcdoc` attribute of an iframe; the browser renders exactly that inner document, so it is written unescaped.
 */
internal fun plotPage(plot: Plot): String {
    val wrapped = PlotHtmlExport.buildHtmlFromRawSpecs(
        plot.toSpec(), scriptUrl = scriptUrl(VersionChecker.letsPlotJsVersion), iFrame = true
    )
    return unwrapSrcdoc(wrapped) ?: wrapped
}

/** Inner document of `<iframe ... srcdoc="...">`, unescaped in the reverse order of lets-plot's escaping; null if absent. */
internal fun unwrapSrcdoc(wrapped: String): String? {
    val start = wrapped.indexOf("srcdoc=\"")
    val end = wrapped.lastIndexOf("\"></iframe>")
    if (start < 0 || end <= start) return null
    return wrapped.substring(start + "srcdoc=\"".length, end)
        .replace("&lt;", "<").replace("&quot;", "\"").replace("&amp;", "&")
}

fun buildPalette(seriesNames: List<String>): Pair<List<String>, List<String>> {
    val palette = when (seriesNames.size) {
        0 -> emptyList()
        1 -> listOf("#1f77b4")
        2 -> listOf("#1f77b4", "#ff7f0e")
        else -> seriesNames.indices.map { i ->
            "hsl(${(360.0 / seriesNames.size * i).toInt()},70%,50%)"
        }
    }
    return seriesNames to palette.take(seriesNames.size)
}

/** Longest plain key (bytes): leaves room for the longest suffix ("_auc_dist.html") under the 255-byte file-name limit. */
internal const val MAX_PLAIN_KEY_BYTES = 200

/** Readable prefix kept in a hashed key (bytes), before "_" and the hash. */
internal const val HASHED_KEY_PREFIX_BYTES = 160

/** Hex characters of the hash in a hashed key. */
internal const val KEY_HASH_LENGTH = 12

private fun sanitizeName(raw: String): String =
    raw
        .trim()
        .replace("\\s+".toRegex(), "_")        // spaces → _
        .replace("[^a-zA-Z0-9._-]".toRegex(), "") // remove weird chars

/**
 * Columns whose sanitized name is not a safe file-name part on its own: it is empty, or it equals the sanitized name
 * of another column ignoring case (`a b` / `a_b`, `X(1)` / `X1`, `Q1` / `q1` on case-insensitive file systems).
 */
internal fun ambiguousColumns(names: List<String>): Set<Int> {
    val byKey = names.indices.groupBy { sanitizeName(names[it]).lowercase() }
    return byKey.flatMap { (key, idx) -> if (key.isEmpty() || idx.size > 1) idx else emptyList() }.toSet()
}

private object AmbiguousColumnsCache {
    @Volatile private var names: List<String>? = null
    @Volatile private var ambiguous: Set<Int> = emptySet()

    fun of(current: List<String>): Set<Int> {
        if (names !== current) synchronized(this) {
            if (names !== current) { ambiguous = ambiguousColumns(current); names = current }
        }
        return ambiguous
    }
}

/**
 * Node key and file-name stem of a node's plots (`front_plots/<key>_pf.html`, `<key>.html`) and of tree.jsonl
 * `key` / `parent_key`. Normal names give the readable key `A_AND_B` (sanitized names joined by `_AND_`). When that
 * key is longer than [MAX_PLAIN_KEY_BYTES], or an attribute's sanitized name is empty or shared with another column
 * (ignoring case), the key is a readable prefix plus "_" and [KEY_HASH_LENGTH] hex characters of a SHA-256 over the
 * exact attribute names, so keys are unique, valid file names and the same in every run.
 */
fun nodeKeyOf(attrs: List<Int>, names: List<String>): String {
    val parts = attrs.map { idx -> sanitizeName(names.getOrNull(idx) ?: "X$idx") }
    val plain = parts.joinToString("_AND_")
    val ambiguous = AmbiguousColumnsCache.of(names)
    if (plain.length <= MAX_PLAIN_KEY_BYTES && attrs.none { it in ambiguous }) return plain

    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(attrs.joinToString("\u0000") { names.getOrNull(it) ?: "X$it" }.toByteArray(Charsets.UTF_8))
    val hash = digest.joinToString("") { "%02x".format(it) }.take(KEY_HASH_LENGTH)
    // sanitized names are ASCII, so length in characters = length in bytes
    val prefix = plain.take(HASHED_KEY_PREFIX_BYTES).trimEnd('_')
    return if (prefix.isEmpty()) hash else "${prefix}_$hash"
}

fun attrsToFileName(attrs: List<Int>): String = nodeKeyOf(attrs, columnNames)

fun saveCombinedHtmlHorizontal(
    pfUrl: String,
    rocUrl: String,
    filename: String,
    /** Heading of the right panel: the ROC curves, or the random-AUC histogram at depth 1. */
    secondTitle: String = "ROC Curves"
): String? {
    // currently brute-force solution: change File().name to relativizing the path if structure changes!!!
    fun iframeSrc(url: String): String {
        return try {
            File(java.net.URI(url)).name
        } catch (_: Exception) {
            File(url).name
        }
    }
    return try {
        val out = File(OUTPUT.frontPlotsDir, "$filename.html")

        val html = """
            <html>
            <head>
                <title>$filename</title>
            </head>
            <body style="font-family: sans-serif; margin:0; padding:0;">
                
                <div style="display:flex; width:100%; height:100vh;">
                    
                    <div style="flex:1; padding:10px;">
                        <h3 style="text-align:center;">Pareto Front</h3>
                        <iframe src="${iframeSrc(pfUrl)}" width="100%" height="90%" style="border:none;"></iframe>
                    </div>
                    
                    <div style="flex:1; padding:10px;">
                        <h3 style="text-align:center;">$secondTitle</h3>
                        <iframe src="${iframeSrc(rocUrl)}" width="100%" height="90%" style="border:none;"></iframe>
                    </div>
                
                </div>
                
            </body>
            </html>
        """.trimIndent()

        out.writeText(html)
        return out.canonicalFile.toURI().toString()

    } catch (t: Throwable) {
        println("${YELLOW}[⚠️ Failed to save combined HTML: ${t.message}]${RESET}")
        null
    }
}

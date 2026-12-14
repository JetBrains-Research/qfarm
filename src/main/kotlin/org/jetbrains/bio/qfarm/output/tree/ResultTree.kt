package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.columnNames

fun toDOTFromTrie(
    root: RuleTreeNode = RULE_TREE_ROOT,
    header: List<String> = columnNames,
    title: String = ""
): String {

    val sb = StringBuilder()

    val cumulativeImprovement = cumulativeImprovement(root)

    fun esc(s: String): String =
        s.replace("\\", "\\\\")
            .replace("\"", "\\\"")

    var nextId = 0
    fun newId(): String = "n${nextId++}"

    fun walk(node: RuleTreeNode, id: String = newId()): String {

        // plain label as before; with online epochs the bars are coloured afterwards in the SVG (colorTreeSvg)
        val labelAttr = "label=\"${esc(node.label ?: "")}\""

        val tooltip = esc(
            buildTooltip(
                node,
                cumulativeImprovement,
                header
            )
        )

        val fill = nodeFillColor(
            node,
            cumulativeImprovement
        )

        val border =
            if (node.additionAttrIndex == null)
                "#4B8AE6"
            else
                "#cccccc"

        val urlAttr = node.plots?.combinedUrl?.let {
            """ , URL="${esc(relativeToTreeSvg(it))}", target="_blank" """
        } ?: ""

        sb.appendLine(
            """  $id [$labelAttr, tooltip="$tooltip", fillcolor="$fill", color="$border"$urlAttr];"""
        )

        for (child in node.children) {

            val childId = walk(child, newId())

            val name = child.additionAttrIndex?.let {
                header.getOrNull(it) ?: "attr#$it"
            }

            val p = pValue(child)

            val edgeLabel = buildString {
                if (name != null) append(name)
                if (p != null) append("\np=${"%.4f".format(p)}")
            }

            sb.appendLine(
                """  $id -> $childId [label="${esc(edgeLabel)}"];"""
            )
        }

        return id
    }

    sb.appendLine("digraph G {")
    // title plus the colour legend of the bars
    val legend = EpochColors.legendHex().joinToString("&#160;&#160;&#160;&#160;") { (t, c) -> "<FONT COLOR=\"$c\">&#9608;&#9608;</FONT>&#160;${htmlEsc(t)}" }
    sb.appendLine("""  label=<${htmlEsc(title)}<BR/><FONT POINT-SIZE="12">Bar colours: online epoch of the rules covering each bin; a bin covered by several epochs blends their colours by share</FONT><BR/><FONT POINT-SIZE="12">$legend</FONT>>; labelloc="t"; fontsize=18;""")
    sb.appendLine("""  rankdir=LR; splines=true; overlap=false;""")

    sb.appendLine(
        """  node [
           shape=box,
           style="rounded,filled",
           fillcolor="#f9f9f9",
           color="#cccccc",
           fontsize=11,
           fontname="Courier"
       ];"""
    )

    sb.appendLine("""  edge [color="#999999", arrowsize=0.6];""")

    walk(root)

    sb.appendLine("}")

    return sb.toString()
}

private fun htmlEsc(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace(" ", "&#160;")

/** DOT ids of [toDOTFromTrie]: n0 for the root, then numbered in preorder, children in order. */
private fun preorderIds(root: RuleTreeNode): Map<String, RuleTreeNode> {
    val ids = mutableMapOf<String, RuleTreeNode>()
    fun walk(node: RuleTreeNode) {
        ids["n${ids.size}"] = node
        node.children.forEach { walk(it) }
    }
    walk(root)
    return ids
}

private fun svgUnescape(s: String) =
    s.replace("&#45;", "-").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")

/**
 * Colours the coverage bars of the tree SVG written by dot from [toDOTFromTrie] by online epoch. Each bar stays one text element and gets inline coloured tspans, so the
 * layout dot computed does not change.
 */
fun colorTreeSvg(svg: java.io.File, root: RuleTreeNode = RULE_TREE_ROOT) {
    if (!svg.exists()) return
    val ids = preorderIds(root)
    val title = Regex("""<title>(n\d+)</title>""")
    val text = Regex("""^(\s*<text[^>]*>)(.*)(</text>\s*)$""")
    var node: RuleTreeNode? = null
    var attr: String? = null
    val lines = svg.readLines().map { line ->
        title.find(line)?.let { node = ids[it.groupValues[1]]; attr = null }
        val m = text.find(line) ?: return@map line
        val content = m.groupValues[2]
        val shares = attr?.let { node?.labelEpochs?.get(it) }
        when {
            content.endsWith(":") -> { attr = svgUnescape(content.removeSuffix(":")); line }
            shares != null && content.startsWith("|") && content.endsWith("|") ->
                // dot writes runs of spaces as "&#160;"; decode for the bins, write every space as &#160; again
                m.groupValues[1] + EpochColors.runs(content.replace("&#160;", " "), shares).joinToString("") { (t, c) ->
                    val tx = t.replace(" ", "&#160;")
                    if (c == null) tx else """<tspan fill="${EpochColors.hex(c)}">$tx</tspan>"""
                } + m.groupValues[3]
            else -> line
        }
    }
    svg.writeText(lines.joinToString("\n", postfix = "\n"))
}

/** Number of nodes of the tree, root included. */
fun countNodes(root: RuleTreeNode): Int {
    var n = 0
    val stack = ArrayDeque<RuleTreeNode>().apply { add(root) }
    while (stack.isNotEmpty()) {
        val node = stack.removeLast()
        n++
        stack.addAll(node.children)
    }
    return n
}

/**
 * Writes [dotFile] from [toDOTFromTrie]. Skipped (with a message) when the tree has more than
 * [maxNodes] nodes (negative = no limit); then neither the DOT file nor the SVG picture is made.
 * Returns whether [dotFile] was written; pass the result to [drawTreeSvg] at the end of the run.
 */
fun writeTreeDot(
    root: RuleTreeNode,
    header: List<String>,
    dotFile: java.io.File,
    svgFile: java.io.File,
    maxNodes: Int = org.jetbrains.bio.qfarm.params.outputParams.svgMaxNodes,
): Boolean {
    val n = countNodes(root)
    if (maxNodes >= 0 && n > maxNodes) {
        println("\nTree picture skipped: $n nodes > --svg-max-nodes $maxNodes (${dotFile.name} / ${svgFile.name} not written; " +
                "all other outputs are complete)")
        return false
    }
    dotFile.writeText(toDOTFromTrie(root, header = header))
    return true
}

/**
 * Draws [svgFile] from [dotFile] with Graphviz ([renderTreeSvg]: optional, never throws) and colours its
 * bars by epoch ([colorTreeSvg]). Call it last, so a missing or failing Graphviz cannot affect the other
 * result files. Does nothing when [dotWritten] is false (tree above `--svg-max-nodes`).
 * Returns whether the picture was written.
 */
fun drawTreeSvg(
    dotWritten: Boolean,
    root: RuleTreeNode,
    dotFile: java.io.File,
    svgFile: java.io.File,
): Boolean {
    if (!dotWritten) return false
    if (!renderTreeSvg(dotFile, svgFile)) return false
    colorTreeSvg(svgFile, root)
    return true
}

package org.jetbrains.bio.qfarm.output.tree

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TreeSvgTest {

    @TempDir
    lateinit var dir: File

    private val dotFile by lazy { File(dir, "tree.dot").apply { writeText("digraph G { a -> b; }") } }
    private val svgFile by lazy { File(dir, "tree.svg") }

    private fun graphvizInstalled(): Boolean = try {
        ProcessBuilder("dot", "-V").redirectErrorStream(true).start().waitFor() == 0
    } catch (e: IOException) {
        false
    }

    @Test
    fun `a missing dot command is skipped without throwing`() {
        assertFalse(renderTreeSvg(dotFile, svgFile, dotCommand = "qfarm-no-such-graphviz-dot"))
        assertFalse(svgFile.exists())
        assertTrue(dotFile.exists(), "the DOT file itself is kept")
    }

    @Test
    fun `an installed dot renders the svg`() {
        assumeTrue(graphvizInstalled(), "Graphviz is not installed")
        assertTrue(renderTreeSvg(dotFile, svgFile))
        assertTrue(svgFile.readText().contains("<svg"))
    }

    @Test
    fun `a dot failure is reported and leaves no svg`() {
        assumeTrue(graphvizInstalled(), "Graphviz is not installed")
        dotFile.writeText("this is not a graph {")
        assertFalse(renderTreeSvg(dotFile, svgFile))
        assertFalse(svgFile.exists())
    }
}

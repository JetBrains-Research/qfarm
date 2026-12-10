package org.jetbrains.bio.qfarm.output.tree

import org.jetbrains.bio.qfarm.params.RESET
import org.jetbrains.bio.qfarm.params.YELLOW
import java.io.File
import java.io.IOException

/**
 * Renders [dotFile] to [svgFile] with the Graphviz `dot` command.
 *
 * Graphviz is optional: if [dotCommand] is not installed or fails, a warning is printed,
 * no SVG is left behind, and `false` is returned. It never throws, so a missing Graphviz
 * cannot stop the other result files from being written.
 */
fun renderTreeSvg(dotFile: File, svgFile: File, dotCommand: String = "dot"): Boolean {
    val process = try {
        ProcessBuilder(dotCommand, "-Tsvg", dotFile.absolutePath, "-o", svgFile.absolutePath)
            .redirectErrorStream(true)
            .start()
    } catch (e: IOException) {
        warn(
            "Graphviz '$dotCommand' not found, skipped ${svgFile.name}. " +
                "Install Graphviz and run: dot -Tsvg ${dotFile.path} -o ${svgFile.path}"
        )
        return false
    }

    // Read the output before waiting: an undrained pipe can block dot on large trees.
    val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
    val exitCode = process.waitFor()

    if (exitCode != 0) {
        svgFile.delete()
        warn(
            "Graphviz '$dotCommand' failed (exit code $exitCode), skipped ${svgFile.name}" +
                if (output.isNotEmpty()) ":\n$output" else ""
        )
        return false
    }
    return true
}

private fun warn(message: String) = println("${YELLOW}WARNING: $message$RESET")

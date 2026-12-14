package org.jetbrains.bio.qfarm.params

/**
 * Output settings that do not change the search (not written to the logs).
 *
 * [svgMaxNodes]: full_tree.dot / full_tree.svg are drawn only for trees with at most this many nodes (root included);
 * Graphviz takes very long on large trees and the picture cannot be read anyway. 0 = never draw, a negative value =
 * always draw. All other outputs are written for any size.
 */
data class OutputParams(
    val svgMaxNodes: Int = 2000,
)

/** Active settings; set by the CLI (search and validate). */
var outputParams = OutputParams()

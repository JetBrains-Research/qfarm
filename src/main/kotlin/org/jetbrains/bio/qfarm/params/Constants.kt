package org.jetbrains.bio.qfarm.params

const val RED = "\u001B[31m"
const val RESET = "\u001B[0m"
const val BLUE = "\u001B[34m"
const val YELLOW = "\u001B[33m"
const val CYAN = "\u001B[36m\u001B[1m"
const val PURPLE = "\u001B[35m"
const val GREEN  = "\u001B[32m"

/** A column with at most this many distinct values is treated as discrete (search, validate and check). */
const val DISCRETE_MAX_DISTINCT = 16

enum class RocComparisonMode {
    CHILD,
    CHILD_PLUS_PARENT,
    MERGE
}


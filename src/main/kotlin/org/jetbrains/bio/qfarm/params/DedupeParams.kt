package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable

/** Which rules count as duplicates (--dedupe). */
@Serializable
enum class DedupeKey {
    /** Keep every rule (earlier versions). */
    OFF,

    /** Rules that select exactly the same rows: one is kept. */
    ROWS
}

/**
 * Duplicate rules of a full evolution's final front, removed once after the evolution. Cheap evolutions are never
 * affected.
 */
@Serializable
data class DedupeParams(
    val key: DedupeKey = DedupeKey.ROWS,
) {
    /** Cleaning of the final front is requested. */
    val final: Boolean get() = key != DedupeKey.OFF
}

/** Active settings; set by the CLI (search) and restored by validate. */
var dedupeParams = DedupeParams()

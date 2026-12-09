package org.jetbrains.bio.qfarm.evolution.stopping

import io.jenetics.engine.EvolutionResult
import io.jenetics.ext.moea.Vec
import org.jetbrains.bio.qfarm.core.AttributeGene

/**
 * Runs a [StopCriterion] for one evolution and remembers the first generation on which it fired.
 *
 * It never uses the random generator, so it does not change the evolution.
 */
class StopMonitor(private val criterion: StopCriterion) {

    /** First generation on which the criterion fired, or null. */
    var stopGeneration: Long? = null
        private set

    /** Last generation seen by [observe]. */
    var lastResult: EvolutionResult<AttributeGene, Vec<DoubleArray>>? = null
        private set

    /** Feeds one generation to the criterion. Returns true when it says stop. */
    fun observe(result: EvolutionResult<AttributeGene, Vec<DoubleArray>>): Boolean {
        lastResult = result
        val observation = criterion.update(result.generation(), result.population())
        if (observation.shouldStop && stopGeneration == null) stopGeneration = result.generation()
        return observation.shouldStop
    }
}

package org.jetbrains.bio.qfarm.params

import kotlinx.serialization.Serializable
import kotlin.math.max

/**
 * Settings of the evolution stop criterion, kept in one place. Every evolution, cheap and full, ends on the
 * generation where the criterion fires (--evo-*-gen stays the cap).
 * `search` sets [windowLength], [maxStdDev] and [limitPerIndividual] from the command line
 * (--stop-window, --stop-std-limit, --stop-std-per-pop; --stop-std-fixed X = maxStdDev X with
 * limitPerIndividual 0); the values below are the defaults.
 * `validate` restores the settings of the original run from its log.jsonl.
 *
 * Criterion: Rudenko and Schoenauer (2004), "A steady performance stopping criterion for
 * Pareto-based evolutionary algorithms". d(l) is the largest crowding distance among the
 * first-front individuals of generation l; the evolution stops once the standard deviation
 * of d over the last [windowLength] generations is at most the limit.
 *
 * The level where that standard deviation settles falls as about 5 / population, so the limit
 * follows the evolution's population: limit = max([maxStdDev], [limitPerIndividual] / population),
 * see [limitFor]. With the defaults: 0.035 at the default cheap population 200, 0.047 at 150,
 * 0.023 at full population 300, 0.02 from 350 up. Each evolution, cheap or full, gets the limit of its own population.
 * Below population 150 the rule is not recommended (small fronts are too jumpy to stop safely).
 */
@Serializable
data class StopCriterionParams(

    /** Name written to the outputs, so runs with different criteria can be told apart. */
    val criterion: String = "crowding-stability",

    // ---- window ----------------------------------------------------------------------------

    /** L: number of consecutive generations over which d(l) must be stable. */
    val windowLength: Int = 40,

    /** The criterion cannot fire before this generation (the window also needs [windowLength] values). */
    val minGenerations: Int = 40,

    // ---- limit (delta_lim) -------------------------------------------------------------------

    /**
     * Fixed part of the limit and its lower bound: the criterion fires when the standard deviation
     * of d over the window is at most [limitFor] (population), which is never below this value.
     */
    val maxStdDev: Double = 0.02,

    /**
     * Population-scaled part of the limit: limit = max([maxStdDev], limitPerIndividual / population).
     * 7 is the smallest constant that fired in every tuning run; 10 to 15 behaved the same.
     * 0 = fixed limit [maxStdDev] for every population.
     */
    val limitPerIndividual: Double = 7.0,
) {
    init {
        require(windowLength >= 2) { "windowLength must be >= 2, was $windowLength" }
        require(minGenerations >= 1) { "minGenerations must be >= 1, was $minGenerations" }
        require(maxStdDev >= 0.0) { "maxStdDev must be >= 0, was $maxStdDev" }
        require(limitPerIndividual >= 0.0) { "limitPerIndividual must be >= 0, was $limitPerIndividual" }
    }

    /** Limit for an evolution with population [popSize]: max([maxStdDev], [limitPerIndividual] / popSize). */
    fun limitFor(popSize: Int): Double {
        require(popSize > 0) { "popSize must be > 0, was $popSize" }
        return max(maxStdDev, limitPerIndividual / popSize)
    }
}

/** Active stop-criterion settings; mutable so the CLI (search) and validate can override them. */
var stopParams = StopCriterionParams()

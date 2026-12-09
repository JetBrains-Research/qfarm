package org.jetbrains.bio.qfarm.util

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

/**
 * Time spent in each part of a run, summed over all calls (and over all threads: evolutions run in parallel, so the sum of
 * a part can exceed the wall time). Written to the tree.jsonl summary (`timings`). Output only: it changes no result.
 * Names: "<PHASE>.<part>" (CHEAP / FULL), "FIT.<part>", "BASELINE.total", "STAGE.<stage>_wall", "OUTPUT.<part>".
 */
object Timings {
    private val nanos = ConcurrentHashMap<String, LongAdder>()
    private val counts = ConcurrentHashMap<String, LongAdder>()

    fun add(name: String, ns: Long) {
        nanos.computeIfAbsent(name) { LongAdder() }.add(ns)
        counts.computeIfAbsent(name) { LongAdder() }.increment()
    }

    inline fun <T> time(name: String, block: () -> T): T {
        val t0 = System.nanoTime()
        try {
            return block()
        } finally {
            add(name, System.nanoTime() - t0)
        }
    }

    /** name -> (seconds, calls), sorted by name. */
    fun snapshot(): Map<String, Pair<Double, Long>> =
        nanos.keys.sorted().associateWith { (nanos[it]!!.sum() / 1e9) to (counts[it]?.sum() ?: 0L) }

    fun reset() {
        nanos.clear(); counts.clear()
    }
}

package org.jetbrains.bio.qfarm.logger

/** hh:mm:ss, or "--:--:--" for a negative or non-finite value (progress and ETA lines). */
internal fun formatClock(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0.0) return "--:--:--"
    val rounded = seconds.toLong()
    return "%02d:%02d:%02d".format(rounded / 3600, (rounded % 3600) / 60, rounded % 60)
}

/** Seconds with three decimals ("1.234 s"), or "--" for a negative or non-finite value. */
internal fun formatPreciseSeconds(seconds: Double): String {
    if (!seconds.isFinite() || seconds < 0.0) return "--"
    return "%.3f s".format(seconds)
}

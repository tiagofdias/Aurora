package app.aurora.core

/** Pictures shown and lost since a stream opened. */
data class Frames(val shown: Long, val lost: Long)

/** How a live stream did over the last minute. */
data class HealthReport(
    val level: Level,
    val stops: Int,
    val stoppedMs: Long,
    /** Part of the pictures that never showed; null when the player doesn't count them. */
    val lost: Float?,
    /** Bad enough to look for another version. */
    val poor: Boolean,
    /** Compares versions: 0 is flawless, and higher is worse. */
    val trouble: Float,
) {
    enum class Level { Stable, Unstable, Stopped }
}

/**
 * Watches a live stream for stops, a frozen picture and lost frames. Give it a look at the player a few
 * times a second. The desktop app has the same rules in health.rs.
 */
class StreamHealth {
    /** [frames] is null when the player counted none. */
    private class Slice(val end: Long, val ms: Long, var stopped: Boolean, val frames: Frames?)

    private class Look(val at: Long, val playing: Boolean, val frames: Frames?)

    private val slices = ArrayDeque<Slice>()
    private var last: Look? = null

    /**
     * The picture moved at a normal pace before. Some radio stations send a still picture once a second, and
     * that isn't a stop.
     */
    private var moves = false

    /** [frames] is null when the player doesn't count them. */
    fun observe(now: Long, playing: Boolean, frames: Frames?): HealthReport {
        val before = last
        last = Look(now, playing, frames)
        if (before != null) {
            slices += Slice(now, now - before.at, stopped = !before.playing, grown(before.frames, frames))
            while (now - slices.first().end >= WINDOW_MS) slices.removeFirst()
        }
        val frozen = markFrozen(now)
        return report(!playing || frozen, counted = frames != null)
    }

    /** Whether the picture is frozen. If so, it was so for all of [FROZEN_MS]. */
    private fun markFrozen(now: Long): Boolean {
        val recent = slices.takeLastWhile { now - it.end < FROZEN_MS }
        if (recent.any { it.frames == null }) return false
        val shown = recent.sumOf { it.frames?.shown ?: 0 }
        if (shown >= MOVING) moves = true
        val frozen = moves && shown < MOVING && recent.sumOf { it.ms } >= FROZEN_MS
        if (frozen) recent.forEach { it.stopped = true }
        return frozen
    }

    /** Playback was paused: the time until the next look doesn't count. */
    fun pause() {
        last = null
    }

    /** Players start counting again when they open a new decoder. */
    private fun grown(before: Frames?, now: Frames?): Frames? {
        if (before == null || now == null) return null
        fun since(before: Long, now: Long) = if (now >= before) now - before else now
        return Frames(since(before.shown, now.shown), since(before.lost, now.lost))
    }

    private fun report(stoppedNow: Boolean, counted: Boolean): HealthReport {
        val stops = ArrayList<Long>()
        var running = 0L
        for (s in slices) {
            if (s.stopped) running += s.ms else { stops += running; running = 0 }
        }
        stops += running
        val current = if (stoppedNow) running else 0
        // Live streams run dry for a moment all the time.
        stops.removeAll { it < STOP_MS }
        val stoppedMs = stops.sum()
        val watchedMs = slices.sumOf { it.ms }
        val shown = slices.sumOf { it.frames?.shown ?: 0 }
        val missed = slices.sumOf { it.frames?.lost ?: 0 }
        val lost = if (counted && shown + missed > 0) missed.toFloat() / (shown + missed) else null
        val losing = lost ?: 0f
        return HealthReport(
            level = when {
                current >= STOP_MS -> HealthReport.Level.Stopped
                stops.size >= 2 || stoppedMs >= 4_000 || losing >= 0.05f -> HealthReport.Level.Unstable
                else -> HealthReport.Level.Stable
            },
            stops = stops.size,
            stoppedMs = stoppedMs,
            lost = lost,
            poor = current >= 8_000 || stops.size >= 3 || stoppedMs >= 10_000 || (losing >= 0.15f && watchedMs >= 15_000),
            trouble = (if (watchedMs > 0) stoppedMs.toFloat() / watchedMs else 0f) + losing,
        )
    }

    private companion object {
        const val WINDOW_MS = 60_000L
        const val STOP_MS = 1_000L

        /**
         * The picture is frozen when it moved fewer than [MOVING] times in this long. Not zero, because some
         * players still show one frame a second while a stream is dry.
         */
        const val FROZEN_MS = 1_500L
        const val MOVING = 5
    }
}

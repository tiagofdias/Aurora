package app.aurora.core

/**
 * Chooses the version to go on with when one fails or plays badly. Every version gets one go. When all
 * of them had theirs, it settles on the least bad one for a while: then the user's own connection is
 * likely the problem, and hopping on would only add interruptions.
 */
class VersionHopper<V>(private val versions: List<V>) {
    val size: Int get() = versions.size
    private val tried = LinkedHashMap<V, Float>()
    private var restsUntil: Long? = null

    fun resting(now: Long): Boolean = restsUntil.let { it != null && now < it }

    /** The version to play instead of [current]; null when none is better. */
    fun leave(current: V, trouble: Float, now: Long): V? {
        if (restsUntil != null && !resting(now)) {
            tried.clear()
            restsUntil = null
        }
        tried[current] = trouble
        versions.find { it !in tried }?.let { return it }
        restsUntil = now + REST_MS
        return tried.filterValues { it < FAILED }.minByOrNull { it.value }?.key?.takeIf { it != current }
    }

    companion object {
        /** The trouble of a version that didn't play at all. */
        const val FAILED = Float.POSITIVE_INFINITY
        private const val REST_MS = 10 * 60_000L
    }
}

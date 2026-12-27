package app.aurora.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.decodeFromJsonElement

/** A game on Portuguese TV, from the MATCH-FINDER feed. */
data class Game(
    val home: String,
    val away: String,
    val competition: String,
    val start: Instant,
    /** [start] is when the broadcast begins, not a confirmed kick-off. */
    val broadcastTime: Boolean,
    val channels: List<String>,
    /** The feed gives no end, so this is how long the sport usually takes. */
    private val length: Duration,
) {
    private val end: Instant get() = start + length

    fun onNow(now: Instant): Boolean = now in start..<end

    /** Still on, or coming up in the next days. */
    fun relevant(now: Instant): Boolean = now < end && start < now + Duration.ofDays(DAYS_AHEAD)

    companion object {
        /** Published every few hours by github.com/tiagofdias/MATCH-FINDER. */
        const val FEED_URL = "https://tiagofdias.github.io/MATCH-FINDER/matches.json"

        /** The country whose channels the feed names. */
        const val COUNTRY = "PT"
        private const val DAYS_AHEAD = 7L
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** The feed's games that MATCH-FINDER itself would show, earliest first. */
        fun parse(text: String): List<Game> = json.decodeFromString<Feed>(text).groups
            .flatMap { it.matches }
            // Read one by one, so an odd entry doesn't cost the whole list.
            .mapNotNull { m -> runCatching { json.decodeFromJsonElement<Entry>(m).toGame() }.getOrNull() }
            .sortedBy { it.start }

        private val shortDay = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)

        fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
            today -> "Today"
            today.plusDays(1) -> "Tomorrow"
            else -> day.format(shortDay)
        }
    }

    @Serializable
    private class Feed(val groups: List<Day>)

    @Serializable
    private class Day(val matches: List<JsonElement>)

    @Serializable
    private class Entry(
        @SerialName("home_team") val home: String,
        @SerialName("away_team") val away: String,
        @SerialName("kickoff_time") val kickoff: String,
        val channels: List<String>,
        @SerialName("time_basis") val timeBasis: String? = null,
        @SerialName("kickoff_verified") val kickoffVerified: Boolean? = null,
        @SerialName("classification_verified") val classificationVerified: Boolean? = null,
        val competition: String? = null,
        val sport: String? = null,
        val gender: String? = null,
        val squad: String? = null,
    ) {
        fun toGame(): Game? {
            val broadcast = timeBasis == "broadcast"
            val trusted = classificationVerified == true && (broadcast || kickoffVerified == true)
            if (!trusted || channels.isEmpty() || home.isBlank() || away.isBlank()) return null
            // "Basquetebol - NBA" is just "NBA" on a card.
            var label = competition.orEmpty().substringAfter(" - ").trim().ifEmpty { sport.orEmpty() }
            if (gender == "Feminino" && !label.contains("femin", true)) label += ", women"
            if (!squad.isNullOrBlank()) label += ", ${squad.trim()}"
            val minutes = when (sport) {
                "Futebol", "Andebol", "Futsal", "Rugby" -> 130L
                "Futebol Americano" -> 210L
                else -> 165L
            }
            return Game(
                home.trim(), away.trim(), label, OffsetDateTime.parse(kickoff).toInstant(), broadcast, channels,
                Duration.ofMinutes(minutes),
            )
        }
    }
}

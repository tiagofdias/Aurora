package app.aurora.core

import kotlin.math.abs

/**
 * Providers list a movie or series once per quality and category: "Half Man (GB)" and "Half Man (GB) 4K".
 * This joins them into one title that knows its versions, as [Library] does for channels.
 */
object Copies {
    private class Reading(val at: Int, val title: Title, val name: String, val country: String, val height: Int, val rough: Boolean)

    private class Work(val year: Int, val country: String) {
        val members = ArrayList<Reading>()
    }

    fun merge(all: Catalogue): Catalogue {
        val byName = all.titles.mapIndexed { i, t -> read(i, t) }.groupBy { key(it.name) }
        val works = byName.flatMap { (key, same) -> if (key.isEmpty() || same.size == 1) same.map(::listOf) else tellApart(same) }
        return all.copy(titles = works.sortedBy { w -> w.minOf { it.at } }.map { join(it, all.categories) })
    }

    /** The episodes of every version of a series together. The best version that has an episode comes first. */
    fun episodes(versions: List<Pair<Title, List<Episode>>>): List<Episode> {
        val found = LinkedHashMap<Triple<Int, Int, Int>, LinkedHashMap<Long, Episode>>()
        for ((title, episodes) in versions) {
            // A list may use a number twice; those are different episodes.
            val used = HashMap<Pair<Int, Int>, Int>()
            for (e in episodes) {
                val nth = used.merge(e.season to e.number, 1, Int::plus)!!
                found.getOrPut(Triple(e.season, e.number, nth)) { LinkedHashMap() }[title.id] = e
            }
        }
        return found.values.map { copies ->
            val best = copies.values.first()
            best.copy(plot = copies.values.map { it.plot }.firstOrNull { it.isNotBlank() }.orEmpty(), copies = copies)
        }.sortedWith(compareBy({ it.season }, { it.number }))
    }

    /** Splits titles with the same name into works: remakes differ in year, "The Office (US)" and "(UK)" in country. */
    private fun tellApart(same: List<Reading>): List<List<Reading>> {
        val works = ArrayList<Work>()
        // Those that say the most go first, so the vague ones can join them.
        for (r in same.sortedWith(compareBy({ it.title.year == 0 }, { it.country.isEmpty() }))) {
            val year = r.title.year
            // Providers disagree by a year when a title came out around New Year.
            val fits = works.filter { w ->
                (year == 0 || w.year == 0 || abs(year - w.year) <= 1) && (r.country.isEmpty() || w.country.isEmpty() || r.country == w.country)
            }
            val work = fits.find { it.year == year && it.country == r.country } ?: fits.filter { it.year == year }.singleOrNull() ?: fits.singleOrNull()
                ?: Work(year, r.country).also(works::add)
            work.members += r
        }
        return works.map { it.members }
    }

    private fun join(members: List<Reading>, categories: List<String>): Title {
        if (members.size == 1) return members[0].title
        fun group(r: Reading) = categories.getOrElse(r.title.category) { "" }
        val ranked = members.map { it to English.distance(it.title.fullName, group(it)) }.sortedWith(
            compareBy<Pair<Reading, Int>> { it.second }.thenBy { it.first.rough }
                .thenByDescending { (r) -> maxOf(r.height, qualityOf(group(r))).let { if (it == 0) USUAL else it } }.thenByDescending { it.first.title.added },
        ).map { it.first }
        val best = ranked.first()
        val titles = ranked.map { it.title }
        return best.title.copy(
            name = best.name + if (best.country.isEmpty()) "" else " (${best.country})",
            // Posters of 4K versions often have the provider's stamps on them.
            poster = ranked.sortedBy { it.height }.map { it.title.poster }.firstOrNull { it.isNotBlank() }.orEmpty(),
            rating = titles.firstOrNull { it.rating > 0 }?.rating ?: 0f,
            year = titles.firstOrNull { it.year > 0 }?.year ?: 0,
            added = titles.maxOf { it.added },
            label = "",
            copies = ranked.map { it.title.copy(group = group(it)) },
        )
    }

    /** What a version promises, such as "4K"; null when it says nothing. */
    fun qualityOf(version: Title): String? =
        Dedupe.qualityLabel(maxOf(read(0, version).height, qualityOf(version.group)))

    private fun qualityOf(category: String): Int = English.plain(category).split(nonWord).maxOf { heights[it.uppercase()] ?: 0 }

    /** Takes the tags off the end of a name: "Half Man (GB) 4K" is "Half Man", GB, 2160. */
    private fun read(at: Int, title: Title): Reading {
        var name = English.plain(title.name)
        var country = ""
        var height = 0
        var rough = false
        fun note(word: String) {
            height = maxOf(height, heights[word] ?: 0)
            rough = rough || word in recordings
        }
        while (true) {
            val box = boxAtEnd.matchEntire(name)
            if (box != null) {
                val words = box.groupValues[2].uppercase().split(nonWord).filter { it.isNotEmpty() }
                val place = words.singleOrNull()?.takeIf { it == box.groupValues[2] && it != "EN" && it !in heights && English.language(it) != null }
                if (place == null && (words.isEmpty() || words.any { it !in heights && it !in recordings && it !in notes && English.language(it) == null })) break
                if (place != null) country = countries[place] ?: place else words.forEach(::note)
                name = box.groupValues[1]
            } else {
                val end = wordAtEnd.matchEntire(name) ?: break
                val raw = end.groupValues[2]
                val word = raw.uppercase()
                if (word !in heights && word !in recordings || raw != word && !raw[0].isDigit()) break
                note(word)
                name = end.groupValues[1]
            }
        }
        return Reading(at, title, name, country, height, rough)
    }

    private fun key(name: String): String = foldAccents(name.replace("&", " and ")).filter(Char::isLetterOrDigit)

    /** What a version without a quality tag most likely is. */
    private const val USUAL = 1080
    private val boxAtEnd = Regex("""(.*[^\s\-|])[\s\-|]*[\[(]([^\[\]()]*)[\])]\s*""")
    private val wordAtEnd = Regex("""(.*[^\s\-|])[\s\-|]+(\S+)""")
    private val nonWord = Regex("""[^\p{L}\p{N}]+""")
    private val heights = buildMap {
        for (w in "4K 8K UHD 2160P 3840P".split(' ')) put(w, 2160)
        for (w in "FHD 1080P".split(' ')) put(w, 1080)
        put("720P", 720)
        for (w in "SD 480P 576P".split(' ')) put(w, 480)
        // "HD" is on nearly everything, so it says nothing about which version is better.
        for (w in "HD HDR HDR10 HEVC H265 X265 H264 X264 60FPS BLURAY WEBRIP".split(' ')) put(w, 0)
    }

    /** Filmed in a cinema. */
    private val recordings = setOf("CAM", "HDCAM", "TS", "HDTS", "TELESYNC")
    private val notes = setOf("MULTI", "DUAL", "AUDIO", "SUB", "SUBS", "SUBBED", "DOLBY", "ATMOS")
    private val countries = mapOf("UK" to "GB", "GBR" to "GB", "USA" to "US", "CAN" to "CA")
}

package app.aurora.core

/**
 * The loaded channels, one entry per channel. Copies under different quality tags form a family;
 * lists show the family's best version. Immutable: build a new one when the playlist or the hidden
 * countries change. Build it off the main thread.
 */
class Library(val channels: List<Channel> = emptyList(), layout: Layout = Layout()) {
    /** How the user arranged the sections (countries, or categories for playlists without them). */
    data class Layout(val order: List<String> = emptyList(), val hidden: Set<String> = emptySet())

    /** A country, or a category. [key] is stable across refreshes. */
    class Section(val key: String, val name: String, val entries: List<Entry>, val hidden: Boolean)

    /** A channel as lists show it. */
    class Entry(
        /** Names the channel whichever version plays ("PT:sporttv1"). Favorites use it. */
        val key: String,
        val name: String,
        /** Every version, best first. */
        val versions: List<Channel>,
        /** Country name, or the category for playlists without countries. */
        val section: String,
        internal val region: String,
    ) {
        val best: Channel get() = versions.first()
        internal val search: String = foldAccents(name)
    }

    /** Every section, hidden ones included, in the user's order. */
    val sections: List<Section>
    val visibleSections: List<Section> get() = sections.filter { !it.hidden }

    /** Channels outside hidden sections. */
    val entries: List<Entry>
    val byCountry: Boolean
    private val byKey: Map<String, Entry>

    init {
        val groups = channels.map { it.group.trim().ifEmpty { "Other" } }
        val regionOfGroup = regions(groups.distinct())
        val codes = regionOfGroup.values.filter { it.isNotEmpty() }
        byCountry = codes.distinct().size >= 2 && codes.size * 2 >= regionOfGroup.size

        class Family(val region: String) {
            val members = ArrayList<Pair<Channel, Int>>()
            var group = ""
        }

        val families = LinkedHashMap<String, Family>()
        channels.forEachIndexed { i, ch ->
            if (ch.drm || Dedupe.isSeparator(ch.name) || Dedupe.isPlaceholder(ch.name)) return@forEachIndexed
            val region = Countries.codeOf(ch.name) ?: regionOfGroup.getValue(groups[i])
            val id = Dedupe.identity(ch.name, region)
            val family = families.getOrPut(id.key) { Family(region).apply { group = groups[i] } }
            family.members += ch to id.height
        }
        // Mixed categories ("TENNIS LIVE") carry no country. When exactly one country has a channel
        // of that name, the copy joins it.
        val byRest = families.keys.filter { !it.startsWith(":") }.groupBy { it.substringAfter(':') }
        for (key in families.keys.filter { it.startsWith(":") }) {
            val into = byRest[key.drop(1)]?.singleOrNull() ?: continue
            families.getValue(into).members += families.remove(key)!!.members
        }

        val all = families.map { (key, f) ->
            // Best picture first; the sort is stable, so ties keep the provider's order.
            val ranked = f.members.sortedByDescending { it.second }
            Entry(
                key = key,
                name = Dedupe.shortName(ranked[0].first.name),
                versions = ranked.map { it.first },
                section = if (byCountry) Countries.nameOf(f.region) else f.group,
                region = f.region,
            )
        }
        val grouped = if (byCountry) {
            all.groupBy { it.region }.map { (code, list) ->
                // The country's usual order first (RTP 1, RTP 2, SIC...), then the provider's.
                val sorted = list.sortedBy { Lineup.position(code, it.key.substringAfter(':')) ?: Int.MAX_VALUE }
                Section(code, Countries.nameOf(code), sorted, code in layout.hidden)
            }
        } else {
            all.groupBy { it.section }.map { (name, list) -> Section(name, name, list, name in layout.hidden) }
        }
        val rank = layout.order.withIndex().associate { (i, k) -> k to i }
        sections = grouped.sortedWith(
            compareBy({ byCountry && it.key.isEmpty() }, { rank[it.key] ?: Int.MAX_VALUE }),
        )
        entries = visibleSections.flatMap { it.entries }
        // Favorites and recents keep channels of hidden sections.
        byKey = all.associateBy { it.key }
    }

    fun entry(key: String): Entry? = byKey[key]

    fun section(key: String): Section? = sections.find { it.key == key }

    /** Matches every word in any order; names that start with the query come first. */
    fun search(query: String): List<Entry> {
        val q = foldAccents(query.trim())
        val words = q.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return entries.filter { e -> words.all { it in e.search } }.sortedBy { e ->
            when {
                e.search.startsWith(q) -> 0
                e.search.split(' ').any { it.startsWith(words[0]) } -> 1
                else -> 2
            }
        }
    }

    /** The channel another service calls [name], in [country] or in a category without one. */
    fun channelNamed(name: String, country: String): Entry? {
        val key = Dedupe.identity(name, country).key.substringAfter(':')
        val names = Lineup.aliases(country, key)
        return listOf(country, "").firstNotNullOfOrNull { r -> names.firstNotNullOfOrNull { byKey["$r:$it"] } }
    }

    private companion object {
        /** Region code of each category, "" when it has none. */
        fun regions(groups: List<String>): Map<String, String> {
            val prefixes = groups.associateWith(Countries::prefixOf)
            val tokens = prefixes.values.filterNotNull().groupingBy { it.token }.eachCount()
            // A guessed prefix ("PTI") counts only when several categories share it.
            return prefixes.mapValues { (_, p) -> p?.takeIf { !it.guess || tokens.getValue(it.token) >= 2 }?.code.orEmpty() }
        }
    }
}

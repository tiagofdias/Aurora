package app.aurora.core

/**
 * Takes off the tags providers put in front of movie and series names: "NF - 418" (from Netflix) is
 * "418", and "4K-EN - Heat" is "Heat 4K".
 */
object Tags {
    fun clean(titles: List<Title>): List<Title> {
        // Provider tags open hundreds of names. "CSI - Miami" and "IT - Chapter Two" stand nearly alone.
        val uses = titles.mapNotNull { split(it.name)?.tag }.groupingBy { it }.eachCount()
        return titles.map { t -> clean(t.name) { (uses[it] ?: 0) >= COMMON }.let { if (it == t.name) t else t.copy(name = it, label = t.name) } }
    }

    private fun clean(name: String, common: (String) -> Boolean): String {
        var rest = name
        var sharp: String? = null
        repeat(3) {
            val s = split(rest)?.takeIf { isTag(it, common) } ?: return@repeat
            sharp = sharp ?: s.tag.split(nonWord).find { it in kept }
            rest = s.rest
        }
        return sharp?.takeIf { it !in rest }?.let { "$rest $it" } ?: rest
    }

    private class Opening(val tag: String, val rest: String, /** "|EN|" or "[EN]". */ val boxed: Boolean, val colon: Boolean)

    private fun split(name: String): Opening? {
        val m = opening.matchEntire(name) ?: return null
        val (open, raw, end, rest) = m.destructured
        val tag = English.plain(raw)
        if (tag.isEmpty() || tag.none { it in 'A'..'Z' } && tag !in kept || tag.any { it.isLowerCase() } || rest.none(Char::isLetterOrDigit)) return null
        return Opening(tag, rest.trim(), open.isNotEmpty(), ':' in end)
    }

    private fun isTag(o: Opening, common: (String) -> Boolean): Boolean {
        val words = o.tag.split(nonWord).filter { it.isNotEmpty() }
        val known = words.all { it in services || it in English.filler || English.language(it) != null }
        val certain = o.boxed || words.any { it !in English.alsoWords && it !in ambiguous }
        return when {
            known && certain -> true
            known -> common(o.tag)
            else -> !o.colon && o.tag.length <= 8 && o.tag !in programmes && common(o.tag)
        }
    }

    private const val COMMON = 5
    private val opening = Regex("""\s*([|\[(]?)\s*([^\s|\[\]():][^|\[\]():]{0,17}?)\s*([|\])]+\s*[-–:]?|:|\s[-–—]\s)\s*(.+)""")
    private val nonWord = Regex("""[^\p{L}\p{N}+]+""")
    private val kept = setOf("4K", "8K", "3D")

    /** Netflix, Amazon, Disney+, Apple TV+, HBO, Paramount+, Peacock, Hulu, Discovery+, Crunchyroll... */
    internal val services = setOf(
        "NF", "NETFLIX", "AMZ", "AMZN", "AMAZON", "PRIME", "D+", "DSNP", "DNY", "DISNEY+", "A+", "ATV", "ATV+", "ATVP", "APPLE+", "HBO", "HMAX", "MAX",
        "P+", "PMT", "PMTP", "PCOK", "PEACOCK", "HULU", "DSCP", "DISC+", "CR", "SKST", "SHWT", "STARZ", "STAN", "TOP",
    )
    private val ambiguous = setOf("MAX", "TOP", "PRIME", "STAN", "AMAZON")

    /** Series and leagues whose name opens every title of theirs. */
    private val programmes = setOf("WWE", "UFC", "AEW", "NFL", "NBA", "NHL", "MLB", "F1", "CSI", "NCIS", "BBC", "ESPN", "PBS")
}

package app.aurora.core

import java.text.Normalizer

/**
 * Finds the movies and series an English speaker can follow: spoken in English, or subtitled in it.
 *
 * Playlists have no field for this. Providers write it into names and categories instead: "EN - Heat",
 * "|FR| Films", "KR - Parasite [ENG SUB]", "Netflix [MULTI-SUB]". A title that says nothing is kept,
 * because hiding a movie that is in English is worse than showing one that isn't.
 */
object English {
    /**
     * The catalogue without titles in other languages. The names of categories in other languages are
     * emptied, so they aren't offered; an English title inside one is still found everywhere else.
     */
    fun only(all: Catalogue): Catalogue {
        val own = verdicts(all.titles)
        val yes = IntArray(all.categories.size)
        val no = IntArray(all.categories.size)
        all.titles.forEachIndexed { i, t ->
            if (t.category in yes.indices) if (own[i] == Verdict.No) no[t.category]++ else if (own[i] != null) yes[t.category]++
        }
        val categories = all.categories.mapIndexed { i, c ->
            val name = plain(c)
            // One that says nothing, but is full of titles in other languages, is one of theirs.
            verdict(name, categorySignals(name)) ?: Verdict.No.takeIf { no[i] >= 3 && no[i] > yes[i] * 9 }
        }
        return Catalogue(
            all.categories.mapIndexed { i, c -> if (categories[i] == Verdict.No) "" else c },
            all.titles.filterIndexed { i, t ->
                val category = categories.getOrNull(t.category)
                when {
                    own[i] == Verdict.Subtitled || category == Verdict.Subtitled -> true
                    own[i] != null -> own[i] == Verdict.Yes
                    category != null -> category == Verdict.Yes
                    else -> t.name.none { it in foreignLetters }
                }
            },
        )
    }

    /** Orders versions of one title: spoken in English or unmarked (0), subtitled in it (1), in another language (2). */
    internal fun distance(name: String, category: String): Int {
        val n = plain(name)
        val c = plain(category)
        return when (verdict(n, nameSignals(n) { false }) ?: verdict(c, categorySignals(c))) {
            Verdict.Yes, null -> 0
            Verdict.Subtitled -> 1
            Verdict.No -> 2
        }
    }

    /** What each title's own name says. */
    private fun verdicts(titles: List<Title>): List<Verdict?> {
        val names = titles.map { plain(it.name) }
        // "IT - Chapter Two" is a movie; hundreds of names that start with "IT - " are Italian.
        val openings = names.mapNotNull(::opening).filter { it in alsoWords }.groupingBy { it }.eachCount()
        return names.map { name -> verdict(name, nameSignals(name) { (openings[it] ?: 0) >= CONVINCING }) }
    }

    private enum class Verdict { Yes, Subtitled, No }

    private fun verdict(text: String, signals: List<Boolean>): Verdict? = when {
        englishSubtitles.containsMatchIn(text) -> Verdict.Subtitled
        signals.any { it } -> Verdict.Yes
        signals.isNotEmpty() || text.any(::foreignScript) || foreignVersion.containsMatchIn(text) -> Verdict.No
        else -> null
    }

    /** Each language a category names: true for English. */
    private fun categorySignals(text: String): List<Boolean> {
        val parts = parts(text)
        // "QC - ANIMATION": two capitals in front of a category are a country, even one not listed here.
        val opening = parts.takeIf { it.size > 1 }?.first()?.trim()
        if (opening != null && opening.length == 2 && opening.all { it in 'A'..'Z' } && language(opening) == null && opening !in Tags.services && opening !in notCountries) {
            return listOf(false)
        }
        val codes = parts.flatMapIndexed { i, part ->
            val words = part.words()
            when {
                i == 0 && parts.size > 1 || words.all { language(it) != null || it in filler } -> words.mapNotNull(::language)
                // "Movies EN" and "Kids AR 4K", but not "Do it". Inside a name, "en" is French and Spanish for "in".
                else -> words.filterIndexed { n, w -> w !in alsoWords && (w != "EN" || n == words.lastIndex || n > 0 && language(words[n - 1]) != null) }.mapNotNull(::language)
            }
        }
        return codes + foldAccents(text).split(nonLetters).mapNotNull { if (it == "english") true else if (it in foreignWords) false else null }
    }

    /** Each language a title's tags name. [convincing] says whether a tag that is also a word is meant as one. */
    private fun nameSignals(text: String, convincing: (String) -> Boolean): List<Boolean> {
        val parts = parts(text)
        if (parts.size < 2) return emptyList()
        return parts.flatMapIndexed { i, part ->
            val words = part.words()
            if (words.none { language(it) != null } || words.any { language(it) == null && it !in filler && it !in Tags.services }) return@flatMapIndexed emptyList()
            // "|IT| Title" can only be a tag.
            val sure = i == 0 && text.first() in "|[("
            words.filter { sure || it !in alsoWords || i == 0 && convincing(it) }.mapNotNull(::language)
        }
    }

    private fun opening(name: String): String? = parts(name).takeIf { it.size > 1 }?.first()?.words()?.firstOrNull { language(it) != null }

    private fun parts(text: String): List<String> = text.split(separators).filter { p -> p.any(Char::isLetterOrDigit) }

    private fun String.words() = split(nonWord).filter { it.isNotEmpty() }

    /** Whether a tag such as "EN" or "FR" means English; null when it isn't a language. */
    internal fun language(word: String): Boolean? = when {
        word in englishCodes -> true
        word.any { it !in 'A'..'Z' } -> null
        word in otherCodes || Countries.codeOf(word) != null -> false
        else -> null
    }

    /** Providers decorate names with letters like "ᴱᴺ". */
    internal fun plain(s: String) = (if (s.all { it.code < 128 }) s else Normalizer.normalize(s, Normalizer.Form.NFKC)).trim()

    private fun foreignScript(c: Char) = c.isLetter() && c.code > 0x36F && Character.UnicodeScript.of(c.code) != Character.UnicodeScript.LATIN

    /** Turkish, Polish, Romanian, Czech and Hungarian letters that no English title borrows. */
    private const val foreignLetters = "şŞğĞıİłŁąĄęĘśŚżŻźŹńŃșȘțȚăĂřŘěĚůŮőŐűŰ"

    /** Two capitals that open a category without naming a country, some of them streaming services. */
    private val notCountries = setOf("TV", "HD", "SD", "DC", "XX", "AM", "AP", "DS", "PR", "PM", "PC", "HB", "HM", "SS", "TS", "OK", "UP", "OF", "MY")

    private const val CONVINCING = 5

    private val separators = Regex("""[|\[\](){}:]|\s[-–—]\s""")
    private val nonWord = Regex("""[^\p{L}\p{N}+]+""")
    private val nonLetters = Regex("""[^\p{L}]+""")

    private val englishSubtitles = Regex(
        """\bmulti[ ._-]*(?:lang(?:uage)?s?[ ._-]*)?sub|\b(?:en|eng|english)[ ._-]*(?:soft|hard)?subs?\b|""" +
            """\b(?:en|eng|english)[ ._-]*(?:subbed|subtitle[sd]?)\b|\bsub(?:bed|s|titles?|titled)?[ ._:-]*(?:in[ ._-]+)?(?:en|eng|english)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** Release tags for a dub or subtitles in another language. */
    private val foreignVersion =
        Regex("""\b(?:vostfr|vost|truefrench|vff|vfq|dublad[oa]s?|dobrad[oa]s?|legendad[oa]s?|doblad[oa]s?|subtitulad[oa]s?|lektor|dubbing|k-drama)\b""", RegexOption.IGNORE_CASE)

    private val englishCodes = setOf("EN", "ENG", "ENGLISH", "UK", "GB", "GBR", "US", "USA", "CA", "CAN", "AU", "IE", "IRL", "NZ", "MULTI")
    private val otherCodes = setOf("JA", "JAP", "JPN", "KO", "KOR", "ZH", "CHI", "HI", "HIN", "SV", "DA", "EL", "CS", "UR", "FA", "HE", "NORDIC", "SCAN", "VF", "VOSE", "QC", "SO", "EX", "KZ", "UZ", "GE", "AE", "QA", "KW", "DZ", "SY", "JO", "LY", "YE")

    /** Tags that are also English words or names, so one alone in a title proves nothing. */
    internal val alsoWords = setOf("IT", "US", "IN", "NO", "IS", "AT", "BE", "MY", "ID", "MA", "HE", "HI", "DA", "FA", "CHE", "DEN", "FIN", "CAN", "SCAN", "CHI", "AL", "PE", "FI", "SO", "EX", "GE", "JO", "YE")

    /** What may stand next to a language in the same tag: "4K-EN", "VOD | EN". */
    internal val filler = setOf("4K", "8K", "3D", "HD", "FHD", "UHD", "HDR", "SD", "HEVC", "RAW", "VIP", "VOD", "SUB", "SUBS", "DUB", "DUBBED", "AUDIO", "AND", "+")

    private val foreignWords = (
        "french francais german deutsch deutsche spanish espanol castellano latino latin italian italiano portuguese portugues " +
            "brazilian brasil brasileiro turkish turkce turk arabic hindi bollywood tollywood kollywood tamil telugu malayalam kannada " +
            "marathi bengali bangla punjabi gujarati urdu pakistani indian persian farsi iranian russian polish polskie polski dutch " +
            "nederlands swedish svenska svensk danish danske norwegian norske norsk finnish suomi nordic scandinavian greek albanian " +
            "shqip romanian romanesti hungarian magyar czech cesky slovak bulgarian serbian croatian bosnian exyu balkan ukrainian " +
            "hebrew israeli kurdish korean kdrama chinese japanese filipino thai vietnamese indonesian malay african somali " +
            "france germany spain italy portugal brazil turkey india pakistan russia poland netherlands sweden denmark norway " +
            "finland greece albania romania hungary bulgaria serbia croatia ukraine israel iran korea china japan " +
            "arab arabe arabian egyptian syrian lebanese iraqi khaleeji ramadan islamic tunisian algerian moroccan maghreb maroc algerie " +
            "asian asia africa quebec quebecois belgique belgian swiss schweiz austrian osterreich mexican mexico argentina colombia " +
            "novela novelas telenovela telenovelas nollywood lollywood mollywood sandalwood turkiye slovenian macedonian lithuanian " +
            "latvian estonian icelandic sinhala nepali bhojpuri odia afghan afghanistan pashto dari azeri azerbaijan armenian armenia " +
            "georgian kazakh uzbek mongolian khmer burmese tagalog pinoy malaysia indonesia thailand vietnam philippines taiwan " +
            "taiwanese cantonese mandarin ethiopian amharic swahili scandi benelux filmes peliculas filmy serien seriale dizi diziler " +
            "filmler filmleri enfants kinder infantil arabia norge sverige danmark suomi polska hellas ellada espana italia deutschland " +
            "osterreichisch nederland belgie srbija hrvatska bosna slovenija slovensko cesko magyarorszag rossiya osn shahid rotana mbc " +
            "watchit viu zee5 hotstar sonyliv hoichoi documentaire documentaires spectacle spectacles nouvelle nouveaute nouveautes " +
            "vieille somali somalia"
        ).split(' ').toSet()
}

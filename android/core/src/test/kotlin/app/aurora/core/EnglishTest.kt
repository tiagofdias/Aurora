package app.aurora.core

import kotlin.test.Test
import kotlin.test.assertEquals

class EnglishTest {
    private fun kept(category: String, vararg names: String) =
        English.only(Catalogue(listOf(category), names.mapIndexed { i, n -> Title(i.toLong(), n) })).titles.map { it.name }

    @Test fun `names say the language`() {
        val yes = arrayOf(
            "EN - Heat", "4K-EN - Heat", "|EN| Heat", "ENG: Heat", "Heat [EN]", "ᴱᴺ | Heat", "UK - Broadchurch", "The Office (US)",
            "KR - Parasite [ENG SUB]", "FR - Lupin (MULTI-SUB)", "AR-SUBS EN - Capernaum", "MULTI - Dune", "Oldboy English Subtitles", "EN/FR - Amelie", "NF-EN - Dark",
        )
        val no = arrayOf(
            "FR - Lupin", "|IT| Gomorra", "4K-DE - Dark", "PT: Glória", "AR-SUBS - Heat", "Heat [FR]", "Heat VOSTFR", "Heat (Dublado)",
            "TR | Ezel", "NF-DE - Dark", "Паразиты", "기생충", "LATINO - Heat", "Heat - ES", "Menekşe ile Halil", "Zimna wojna z Łodzi",
        )
        assertEquals(yes.toList(), kept("Drama", *yes, *no))
    }

    @Test fun `ordinary titles aren't tags`() {
        val names = arrayOf(
            "Heat", "IT: Welcome to Derry", "IT - Chapter Two", "US", "NO TIME TO DIE", "MA", "Che: Part One", "The French Dispatch", "The Italian Job",
            "Made in Italy", "NF - Dark Waters", "D+ - Andor", "Amélie", "9-1-1: Lone Star", "Spider-Man: No Way Home", "Mission: Impossible", "Star Trek - DS9",
        )
        assertEquals(names.toList(), kept("Drama", *names))
        val italian = Array(6) { "IT - Film $it" }
        assertEquals(emptyList(), kept("Drama", *italian))
    }

    @Test fun `categories speak for titles that don't`() {
        for (c in listOf("EN| ACTION", "|EN| NETFLIX", "ENGLISH MOVIES", "VOD | EN | Action", "Movies EN", "FR/EN Drama", "Netflix", "Action 4K", "KOREAN [ENG SUB]", "SCI-FI", "UK SERIES", "NF - DRAMA", "HD - Action", "DC - Heroes", "NETFLIX MOVIES DOLBY AUDIO", "UFC", "Christmas", "|MULTI-SUBS| NETFLIX", "Do it"))
            assertEquals(listOf("Heat"), kept(c, "Heat"), c)
        for (c in listOf("FR| ACTION", "|DE| NETFLIX", "Turkish Series", "FILMES PT", "VOD | IT | Cinema", "Bollywood", "Filmes Legendados", "أفلام", "Español", "IN - Hindi", "NO| FILMER", "NETFLIX AR SUBS", "KIDS AR 4K", "FILMS EN FRANCAIS", "K-DRAMA", "Asian Movies", "QC - FILMS VIEILLE", "QC - NETFLIX", "QC - NOËL", "SO - HOLLYWOOD", "NORGE FILM ⁴ᴷ ³⁸⁴⁰ᴾ DOLBY AUDIO", "EX - MOVIES", "OSN+ MOVIES ⁴ᴷ ³⁸⁴⁰ᴾ", "UFC ARABIA", "Ramadan 2026"))
            assertEquals(emptyList(), kept(c, "Heat"), c)
        // The title's own tag wins over its category.
        assertEquals(listOf("EN - Heat"), kept("FR| ACTION", "EN - Heat"))
        assertEquals(emptyList(), kept("ENGLISH MOVIES", "FR - Heat"))
    }

    @Test fun `foreign categories lose their name but not their English titles`() {
        val all = Catalogue(listOf("يعرض الآن أجنبي", "Drama"), listOf(Title(1, "EN - Stick (US)", category = 0), Title(2, "Stick", category = 0), Title(3, "Heat", category = 1)))
        assertEquals(Catalogue(listOf("", "Drama"), listOf(all.titles[0], all.titles[2])), English.only(all))
    }

    @Test fun `a category is judged by what is in it`() {
        val titles = List(12) { Title(it.toLong(), "AR - Film $it") } + Title(20, "EN - Heat") + Title(21, "Film")
        assertEquals(Catalogue(listOf(""), listOf(titles[12])), English.only(Catalogue(listOf("Shahid"), titles)))
    }

    @Test fun `a big catalogue is quick`() {
        val big = Catalogue(listOf("EN| A", "FR| B"), List(100_000) { Title(it.toLong(), "EN - Some Movie Title $it", category = it % 2) })
        val began = System.nanoTime()
        assertEquals(100_000, English.only(big).titles.size)
        println("100k titles: ${(System.nanoTime() - began) / 1_000_000} ms")
    }
}

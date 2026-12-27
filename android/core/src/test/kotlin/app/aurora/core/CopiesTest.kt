package app.aurora.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CopiesTest {
    private val categories = listOf("Drama", "4K Movies", "|FR| Films")
    private fun merge(vararg titles: Title) = Copies.merge(Catalogue(categories, titles.toList()))
    private fun names(vararg names: String) = merge(*names.mapIndexed { i, n -> Vod.splitYear(n).let { (name, year) -> Title(i + 1L, name, year = year) } }.toTypedArray())
        .titles.map { t -> t.versions.map { it.id.toInt() }.sorted() }

    @Test fun `joins the versions of a title`() {
        assertEquals(listOf(listOf(1, 2)), names("Half Man (GB) 4K (2026)", "Half Man (GB) (2026)"))
        assertEquals(listOf(listOf(1, 2, 3, 4)), names("Dune: Part Two (2024)", "Dune Part Two [4K HDR] (2024)", "Dune - Part Two ⁴ᴷ", "Dune Part Two [MULTI-SUB] (2023)"))
        assertEquals(listOf(listOf(1, 2)), names("Fast & Furious", "Fast and Furious 1080p"))
    }

    @Test fun `keeps different titles apart`() {
        assertEquals(listOf(listOf(1), listOf(2)), names("Dune (1984)", "Dune (2021)"))
        assertEquals(listOf(listOf(1), listOf(2), listOf(3)), names("Dune (1984)", "Dune (2021)", "Dune"))
        assertEquals(listOf(listOf(1), listOf(2)), names("The Office (US)", "The Office (UK)"))
        assertEquals(listOf(listOf(1), listOf(2)), names("Alien", "Aliens"))
        assertEquals(listOf(listOf(1), listOf(2)), names("Cam", "Alien CAM"))
        assertEquals(listOf(listOf(1), listOf(2)), names("Avatar", "Avatar 3D"))
        assertEquals(listOf(listOf(1), listOf(2)), names("Source Code", "Code"))
        assertEquals(listOf(listOf(1), listOf(2)), names("4K", "HD"))
    }

    @Test fun `the best version leads`() {
        val one = merge(
            Title(1, "Heat", "plain", rating = 0f, added = 5), Title(2, "Heat CAM", "cam", added = 9),
            Title(3, "Heat 4K", "stamped", year = 1995, rating = 8f, added = 2), Title(4, "Heat 4K", "french", 2, label = "FR - Heat 4K"),
        ).titles.single()
        assertEquals(listOf(3L, 1, 2, 4), one.copies.map { it.id })
        assertEquals("Heat", one.name)
        assertEquals("plain", one.poster)
        assertEquals(listOf(1995, 9L, 8f), listOf(one.year, one.added, one.rating))
        assertEquals("4K", Copies.qualityOf(one.copies[0]))
        assertNull(Copies.qualityOf(one.copies[1]))
        // A category says it too.
        val two = merge(Title(1, "Heat"), Title(2, "Heat", category = 1)).titles.single()
        assertEquals(listOf(2L, 1), two.copies.map { it.id })
        assertEquals("4K", Copies.qualityOf(two.copies[0]))
        assertEquals("The Office (GB)", merge(Title(1, "The Office (UK)"), Title(2, "The Office (UK) 4K")).titles.single().name)
    }

    @Test fun `is in the categories of all its versions`() {
        val c = merge(Title(1, "Heat"), Title(2, "Heat 4K", category = 1))
        for (name in listOf(null, "Drama", "4K Movies")) assertEquals(1, c.shelf(name, TitleSort.Added).size)
        assertEquals(1, c.without(setOf("Drama")).titles.size)
        assertEquals(0, c.without(setOf("Drama", "4K Movies")).titles.size)
    }

    @Test fun `joins episodes, and progress counts for every version`() {
        fun episodes(vararg numbers: Int, from: String) = numbers.map { Episode("$from$it", 1, it, "Episode $it") }
        val show = merge(Title(1, "Heat"), Title(2, "Heat 4K")).titles.single()
        val all = Copies.episodes(listOf(show.copies[0] to episodes(2, 3, from = "k"), show.copies[1] to episodes(1, 2, from = "h")))
        assertEquals(listOf("h1", "k2", "k3"), all.map { it.id })
        assertEquals(mapOf(2L to "k2", 1L to "h2"), all[1].copies.mapValues { it.value.id })

        val old = WatchEntry(1, Kind.Series, 1, "h2", "Heat", position = 100, duration = 3000)
        val s = Settings(activeId = 1, watch = listOf(old))
        assertEquals(old, s.progressOf(1, Kind.Series, show, all[1]))
        assertNull(s.progressOf(1, Kind.Series, show, all[0]))
        val now = s.watchedTitle(old.copy(titleId = show.id, episode = "k3"), show, all[2])
        assertEquals(1, now.continueWatching().size)
        assertEquals(listOf("k3", "h2"), now.watch.map { it.episode })
    }

    @Test fun `remembers a picked version`() {
        val movie = merge(Title(1, "Heat"), Title(2, "Heat 4K")).titles.single()
        val s = Settings().pickingVersion(1, Kind.Movies, movie, movie.copies[1])
        assertEquals(1, s.pickedVersion(1, Kind.Movies, movie)?.id)
        assertNull(s.pickedVersion(2, Kind.Movies, movie))
        assertNull(s.pickingVersion(1, Kind.Movies, movie, null).pickedVersion(1, Kind.Movies, movie))
    }
}

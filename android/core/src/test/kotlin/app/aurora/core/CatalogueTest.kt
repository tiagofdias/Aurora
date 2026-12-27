package app.aurora.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogueTest {
    private val all = Catalogue(
        listOf("Action", "Drama"),
        listOf(
            Title(1, "Old and loved", rating = 8.9f, year = 1994, added = 10), Title(2, "One vote", rating = 10f, year = 2026, added = 40),
            Title(3, "Unrated", year = 2025, added = 50, category = 1), Title(4, "Good", rating = 7.5f, year = 2024, added = 30, category = 1),
        ),
    )

    @Test fun `sorts`() {
        fun ids(sort: TitleSort, category: String? = null) = all.shelf(category, sort).map { it.id }
        assertEquals(listOf(3L, 2, 4, 1), ids(TitleSort.Added))
        assertEquals(listOf(1L, 4, 2, 3), ids(TitleSort.Rated))
        assertEquals(listOf(2L, 3, 4, 1), ids(TitleSort.Released))
        assertEquals(listOf(4L, 3), ids(TitleSort.Rated, "Drama"))
    }

    @Test fun `hides categories by playlist and kind`() {
        val s = Settings(activeId = 1).toggledCategory(Kind.Movies, "Drama")
        assertEquals(setOf("Drama"), s.hiddenIn(Kind.Movies))
        assertEquals(emptySet(), s.hiddenIn(Kind.Series))
        assertEquals(emptySet(), s.copy(activeId = 2).hiddenIn(Kind.Movies))
        assertEquals(emptySet(), s.toggledCategory(Kind.Movies, "Drama").hiddenIn(Kind.Movies))
        assertEquals(listOf(1L, 2), all.without(s.hiddenIn(Kind.Movies)).titles.map { it.id })
    }
}

package app.aurora.core

import kotlin.test.Test
import kotlin.test.assertEquals

class TagsTest {
    private fun clean(vararg names: String) = Tags.clean(names.mapIndexed { i, n -> Title(i.toLong(), n) }).map { it.name }

    @Test fun `provider tags go`() {
        val names = mapOf(
            "NF - 418" to "418", "IN-EN - Warm Bodies" to "Warm Bodies", "4K-EN - Heat" to "Heat 4K", "4K - EN - Heat" to "Heat 4K", "|EN| Heat" to "Heat",
            "[EN] Heat" to "Heat", "EN: Heat" to "Heat", "D+ - Andor" to "Andor", "A+ | Severance" to "Severance", "ᴱᴺ | Heat" to "Heat",
            "NF - Mission: Impossible - Fallout" to "Mission: Impossible - Fallout", "|IT| Gomorra" to "Gomorra",
        )
        assertEquals(names.values.toList(), clean(*names.keys.toTypedArray()))
        assertEquals(List(5) { "Film $it" }, clean(*Array(5) { "XQ - Film $it" }))
    }

    @Test fun `real names stay`() {
        val names = arrayOf(
            "Heat", "IT - Chapter Two", "IT: Welcome to Derry", "CSI: Miami", "MAX - A Dog's Story", "1917", "300: Rise of an Empire", "9-1-1: Lone Star",
            "Spider-Man: No Way Home", "WALL-E", "X-MEN: Apocalypse", "Mission: Impossible - Fallout", "Star Trek - DS9", "(500) Days of Summer", "NF - ", "24 - Redemption",
        )
        assertEquals(names.toList(), clean(*names))
        val wrestling = Array(6) { "WWE - Raw $it" }
        assertEquals(wrestling.toList(), clean(*wrestling))
    }
}

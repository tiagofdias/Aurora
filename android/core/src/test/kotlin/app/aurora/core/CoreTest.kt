package app.aurora.core

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreTest {
    private fun key(name: String, region: String) = Dedupe.identity(name, region).key

    @Test fun `prefixes name countries`() {
        assertEquals(Countries.Prefix("PT", "PTI", true), Countries.prefixOf("PTI MEO RAW"))
        assertEquals("GB", Countries.codeOf("UK| SPORTS"))
        assertEquals("DE", Countries.codeOf("|DE| Nachrichten"))
        assertEquals("EXYU", Countries.codeOf("EX-YU Sport"))
        for (n in listOf("CNN International", "News", "VIP SPORTS", "4K UHD", "NBA League Pass")) assertNull(Countries.codeOf(n), n)
    }

    @Test fun `versions share an identity`() {
        val a = Dedupe.identity("PT: SPORT TV 1", "PT")
        assertEquals(Dedupe.Identity("PT:sporttv1", 0), a)
        val heights = mapOf("4K" to 2160, "HD" to 720, "ᴿᴬᵂ ⁶⁰ᶠᵖˢ" to 0, "Low" to 360, "(FHD)" to 1080)
        for ((tag, h) in heights) assertEquals(Dedupe.Identity(a.key, h), Dedupe.identity("PT: SPORT TV 1 $tag", "PT"), tag)
        for (n in listOf("MEO: SPORT TV 1 ᴿᴬᵂ", "VO | PT: SPORT TV 1", "PLAY+: SPORT TV 1")) assertEquals(a.key, key(n, "PT"), n)
        assertEquals(Dedupe.Identity(a.key, 2160), Dedupe.identity("4K: SPORT TV 1", "PT"))
        for (n in listOf("PT: SPORT TV 2", "PT: SPORT TV +", "US: SPORT TV 1")) assertNotEquals(a.key, key(n, "PT"), n)
        assertEquals(key("PT: Canal 11", "PT"), key("VO: 11", "PT"))
        assertEquals(key("MEO: RTP AÇORES ᴿᴬᵂ", "PT"), key("VO: RTP ACORES ᴴᴰ", "PT"))
        assertEquals(key("MEO: BTV ᴿᴬᵂ", "PT"), key("BENFICA TV 1", "PT"))
        assertEquals(key("SE: V Sport 1 ᴴᴰ ◉ *MULTI* ⁵⁰ᶠᵖˢ", "SE"), key("SE: V SPORT 1 ᴴᴰ ⁵⁰ ᶠᵖˢ ⱽᴵᴾ", "SE"))
        assertNotEquals(key("Csi: Miami", "US"), key("Miami", "US"))
        assertEquals(":sport", key("SPORTᴿᴬᵂ", ""))
    }

    @Test fun `names lose tags and labels`() {
        val names = mapOf(
            "VO: RTP 1 ᴴᴰ" to "RTP 1", "MEO: SIC NOTÍCIAS ᴿᴬᵂ" to "SIC NOTÍCIAS", "AT&T: 4UV" to "4UV",
            "VO | PT: SPORT TV 1" to "SPORT TV 1", "Csi: Miami" to "Csi: Miami", "BBC One (HD)" to "BBC One",
            "SPORT TV +" to "SPORT TV +", "HD" to "HD", "Canal 60 | HD" to "Canal 60",
        )
        for ((from, to) in names) assertEquals(to, Dedupe.shortName(from), from)
        assertTrue(Dedupe.isPlaceholder("- NO EVENT STREAMING - | 8K | SE: MAX PPV 4"))
        assertFalse(Dedupe.isPlaceholder("US: ESPN+ PPV 1 | UFC 310"))
        assertTrue(Dedupe.isSeparator("##### SPORTS #####"))
        assertFalse(Dedupe.isSeparator("PT: SIC"))
    }

    @Test fun `m3u attributes and headers`() {
        val list = M3u.parse(
            """
            #EXTM3U user-agent="Base/1"
            #EXTINF:-1 tvg-id="a" tvg-logo="http://l/1.png" group-title="PT, Sports" tvg-chno=7,PT: SPORT TV 1 HD
            #EXTVLCOPT:http-referrer=https://ref.example/
            http://s/1.m3u8|User-Agent=My%20App&Origin=https://o.example
            #EXTINF:-1,Plain
            #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
            http://s/2.mpd
            http://s/bare.ts
            """.trimIndent().reader(),
        )
        assertEquals(3, list.size)
        val a = list[0]
        assertEquals(listOf("PT: SPORT TV 1 HD", "http://s/1.m3u8", "PT, Sports", "http://l/1.png"), listOf(a.name, a.url, a.group, a.logo))
        assertEquals(7, a.number)
        assertEquals(mapOf("Referer" to "https://ref.example/", "User-Agent" to "My App", "Origin" to "https://o.example"), a.headers)
        assertTrue(list[1].drm)
        assertEquals(mapOf("User-Agent" to "Base/1"), list[1].headers)
        assertFalse(list[2].drm)
    }

    private fun ch(name: String, group: String, url: String = "http://s/${name.hashCode()}") = Channel(name, url, group)

    private val sample = listOf(
        ch("PT: SPORT TV 1", "PTI DESPORTO"), ch("PT: SPORT TV 1 4K", "PTI DESPORTO"), ch("PT: RTP 2", "PTI GERAL"),
        ch("PT: RTP 1 HD", "PTI GERAL"), ch("##### UK #####", "UK| ALL"), ch("UK: BBC One", "UK| ALL"),
        ch("ELEVEN 1", "TENNIS LIVE"), ch("PT: DAZN 1", "PTI DESPORTO"), ch("SPORT TV 1 HD", "TENNIS LIVE"),
    )

    @Test fun `library folds versions into countries`() {
        val lib = Library(sample)
        assertTrue(lib.byCountry)
        assertEquals(listOf("Portugal", "United Kingdom", "Other"), lib.sections.map { it.name })
        // The usual Portuguese order, each channel once, the mixed category's copy folded in.
        assertEquals(listOf("RTP 1", "RTP 2", "SPORT TV 1", "DAZN 1"), lib.sections[0].entries.map { it.name })
        val sport = lib.entry("PT:sporttv1")!!
        assertEquals(3, sport.versions.size)
        assertEquals("PT: SPORT TV 1 4K", sport.best.name)
        assertEquals("DAZN 1", lib.channelNamed("Eleven 1", "PT")?.name)
        assertNull(lib.channelNamed("SPORT TV 6", "PT"))
    }

    @Test fun `layout hides and orders, favorites survive`() {
        val lib = Library(sample, Library.Layout(order = listOf("GB", "PT"), hidden = setOf("PT")))
        assertEquals(listOf("GB", "PT", ""), lib.sections.map { it.key })
        assertTrue(lib.search("sport tv").isEmpty())
        assertEquals("SPORT TV 1", lib.entry("PT:sporttv1")?.name)
    }

    @Test fun `search ranks starts first`() {
        val lib = Library(listOf(ch("My Sport", "A"), ch("Sport 1", "A"), ch("Transport", "A"), ch("News", "A")))
        assertFalse(lib.byCountry)
        assertEquals(listOf("Sport 1", "My Sport", "Transport"), lib.search("spórt").map { it.name })
    }

    @Test fun `movies and series leave the channel list`() {
        assertEquals("Heat" to 1995, Vod.splitYear("Heat (1995)"))
        assertEquals("Heat" to 1995, Vod.splitYear("Heat - 1995"))
        assertEquals("Blade Runner 2049" to 0, Vod.splitYear("Blade Runner 2049"))
        assertEquals("ハウルの動く城" to 2004, Vod.splitYear("ハウルの動く城 (2004)"))
        assertEquals(Vod.EpisodeName("PT: Dark", 2, 10, "Lies"), Vod.episodeOf("PT: Dark - S2 E10 - Lies"))
        assertEquals(Vod.EpisodeName("Friends", 3, 7, ""), Vod.episodeOf("Friends 3x07"))
        assertNull(Vod.episodeOf("Sport TV 1"))
        val s = Vod.split(
            listOf(
                ch("RTP 1", "PT", "http://x/live/1.ts"), ch("Heat (1995)", "Movies | Action", "http://x/movie/5.mp4"),
                ch("Dark S01E02", "Drama", "http://x/series/9.mkv"), ch("Dark S01E01", "Drama", "http://x/series/8.mkv"),
            ),
        )
        assertEquals(listOf("RTP 1"), s.live.map { it.name })
        assertEquals("Heat" to listOf("Action"), s.movies.titles.single().name to s.movies.categories)
        assertEquals(listOf(1, 2), s.series.titles.single().episodes.map { it.number })
    }

    @Test fun `games feed keeps trusted games`() {
        val feed = """{"groups":[{"date":"x","matches":[
            {"home_team":"Sporting","away_team":"Estoril","kickoff_time":"2026-12-22T20:33:00+00:00","time_basis":"broadcast","classification_verified":true,"channels":["SPORT TV 1"],"competition":"Liga Portugal","sport":"Futebol","squad":null},
            {"home_team":"Thunder","away_team":"Pistons","kickoff_time":"2026-12-21T01:00:00+00:00","kickoff_verified":true,"classification_verified":true,"channels":["SPORT TV 1"],"competition":"Basquetebol - NBA","sport":"Basquetebol"},
            {"home_team":"A","away_team":"B","kickoff_time":"2026-12-22T20:00:00+00:00","kickoff_verified":false,"classification_verified":true,"channels":["X"]},
            {"home_team":5}]}]}"""
        val games = Game.parse(feed)
        assertEquals(listOf("NBA", "Liga Portugal"), games.map { it.competition })
        val g = games[1]
        val at = { min: Long -> g.start + Duration.ofMinutes(min) }
        assertEquals(listOf(false, true, true, false), listOf(-1L, 0L, 129L, 130L).map { g.onNow(at(it)) })
        assertFalse(g.relevant(at(-60L * 24 * 8)))
        assertEquals("Fri 25 Dec", Game.dayLabel(LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 22)))
        assertFailsWith<Exception> { Game.parse("<html>") }
    }

    private val source = Source(1, "p", SourceKind.Xtream("http://a:80", "u", "p"), backups = listOf("http://b:80", "http://c:80"))

    @Test fun `failover moves to the fastest working server`() {
        val stay = Failover.apply(source, mapOf("http://a:80" to 300L, "http://b:80" to 50L), 1000)
        assertEquals("http://a:80", stay.origin)
        val moved = Failover.apply(source, mapOf("http://a:80" to null, "http://b:80" to 400L, "http://c:80" to 90L), 1000)
        assertEquals("http://c:80", moved.origin)
        assertTrue("http://a:80" in moved.backups)
    }

    @Test fun `failover drops dead backups after days, never when all fail`() {
        val round = mapOf("http://a:80" to 10L, "http://b:80" to null, "http://c:80" to 10L)
        val later = 1000 + Failover.DROP_AFTER_SECS
        val s = Failover.apply(source, round, 1000)
        assertEquals(2, Failover.apply(s, round, 5000).backups.size)
        assertEquals(listOf("http://c:80"), Failover.apply(s, round, later).backups)
        val down = round.mapValues { null }
        assertEquals(source.backups, Failover.apply(Failover.apply(source, down, 1000), down, later * 2).backups)
    }

    @Test fun `addresses`() {
        assertEquals("http://tv.example:8080", normalizeServer("tv.example:8080/"))
        assertEquals("https://a.b", normalizeServer("https://a.b/player_api.php?username=x"))
        assertEquals("http://b:1/live/1.ts", swapOrigin("http://A:80/live/1.ts", "http://a:80", "http://b:1"))
        assertNull(originOf("content://files/1"))
    }
}

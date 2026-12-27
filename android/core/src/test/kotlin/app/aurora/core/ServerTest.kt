package app.aurora.core

import com.sun.net.httpserver.HttpServer
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URI
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Xtream and the cast relay against a real local HTTP server. */
class ServerTest {
    private val local = InetAddress.getByName("127.0.0.1")
    private val answers = HashMap<String, String>()
    private val seen = ArrayList<Pair<String, String?>>()
    private val server = HttpServer.create(InetSocketAddress(local, 0), 0).apply {
        createContext("/") { x ->
            val action = x.requestURI.query?.substringAfter("action=", "").orEmpty()
            synchronized(seen) { seen += x.requestURI.path to x.requestHeaders.getFirst("Referer") }
            val body = (answers[x.requestURI.path] ?: answers[action])?.toByteArray()
            x.sendResponseHeaders(if (body == null) 404 else 200, body?.size?.toLong() ?: -1)
            body?.let { b -> x.responseBody.use { it.write(b) } }
            x.close()
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val relay = Relay()

    @AfterTest fun stop() {
        relay.close()
        server.stop(0)
    }

    @Test fun `xtream with untidy answers`() {
        val b64 = Base64.getEncoder().encodeToString("Jornal da Noite".toByteArray())
        answers += mapOf(
            "" to """{"user_info":{"auth":1,"status":"Active"}}""",
            "get_live_categories" to """[{"category_id":"3","category_name":"PT| GERAL"}]""",
            "get_live_streams" to """[{"num":1,"name":" PT: SIC HD ","stream_id":"11","category_id":3,"x":{"y":[1]}},{"name":null,"stream_id":null}]""",
            "get_vod_categories" to "{}",
            "get_vod_streams" to """[{"stream_id":"5","name":"Heat (1995)","rating":null,"category_id":"9","container_extension":"mkv"}]""",
            "get_series" to "null",
            "get_series_info&series_id=4" to """{"info":{"plot":" P "},"episodes":{"1":[{"id":"8","episode_num":"2","title":"Dark - S01E02 - Lies","info":{"duration":"00:50:10"}},{"id":7,"episode_num":1,"title":"","info":[]}]}}""",
            "get_short_epg&stream_id=11&limit=4" to """{"epg_listings":[{"title":"$b64","start_timestamp":"100","stop_timestamp":200}]}""",
        )
        val x = Xtream(base, "u", "p")
        val c = x.liveChannels().single()
        assertEquals(listOf("PT: SIC HD", "PT| GERAL", "$base/live/u/p/11.ts"), listOf(c.name, c.group, c.url))
        val movie = x.catalogue(Kind.Movies)
        assertEquals("Heat" to 1995, movie.titles.single().run { name to year })
        assertEquals(listOf("Other"), movie.categories)
        assertTrue(x.catalogue(Kind.Series).titles.isEmpty())
        val info = x.seriesInfo(4)
        assertEquals("P", info.details.plot)
        assertEquals(listOf("Episode 1" to 0, "Lies" to 3010), info.episodes.map { it.title to it.durationSecs })
        assertEquals(Programme("Jornal da Noite", 100, 200), x.guide(11).single())
        answers[""] = """{"user_info":{"auth":0}}"""
        assertFailsWith<AuroraException> { x.checkLogin() }
    }

    private fun get(url: String) = (URI(url).toURL().openConnection() as HttpURLConnection)

    @Test fun `relay rewrites playlists, adds headers and refuses strangers`() {
        answers["/live/a.m3u8"] = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.bin\"\n#EXTINF:4,\nseg 1.ts\n"
        answers["/live/seg 1.ts"] = "VIDEO"
        answers["/live/key.bin"] = "KEY"
        val link = relay.publish("$base/live/a.m3u8", mapOf("Referer" to "https://r/"), local)
        val c = get(link)
        val lines = c.inputStream.reader().readText().lines()
        assertEquals("*", c.getHeaderField("Access-Control-Allow-Origin"))
        assertEquals(Relay.HLS, c.contentType)
        val origin = originOf(link)
        val segment = get(origin + lines[3])
        assertEquals("VIDEO", segment.inputStream.reader().readText())
        assertEquals("video/mp2t", segment.contentType)
        assertEquals("KEY", get(origin + lines[1].substringAfter("URI=\"").trimEnd('"')).inputStream.reader().readText())
        assertTrue(seen.all { it.second == "https://r/" }, "$seen")
        assertEquals(404, get("$origin/guess/s.ts").responseCode)
        // Casting something else closes the old links.
        relay.publish("$base/live/b.m3u8", emptyMap(), local)
        assertFailsWith<ConnectException> { get(link).responseCode }
    }

    @Test fun `a phone can send the TV a playlist`() {
        var form: PlaylistForm? = null
        PhoneSetup(local) { form = it }.use { setup ->
            fun post(body: String) = get(setup.link).run {
                doOutput = true
                outputStream.use { it.write(body.toByteArray()) }
                inputStream.reader().readText()
            }
            assertTrue("Send to TV" in get(setup.link).inputStream.reader().readText())
            assertTrue("Enter both" in post("server=tv.example%3A8080&username=me&password="))
            assertEquals(null, form)
            assertTrue("Sent to your TV" in post("name=&server=tv.example%3A8080&username=me&password=a%26b"))
            assertEquals(SourceKind.Xtream("http://tv.example:8080", "me", "a&b"), form?.toKind())
            assertEquals("tv.example", form?.title)
            assertEquals(404, get(originOf(setup.link) + "/x").responseCode)
        }
        // A login inside an M3U link is worth more as a login.
        val link = PlaylistForm(link = "http://h:80/get.php?username=a&password=b%20c&type=m3u_plus")
        assertEquals(SourceKind.Xtream("http://h:80", "a", "b c"), link.toKind())
    }

    @Test fun `continue watching offers each show once`() {
        val e = WatchEntry(1, Kind.Series, 7, "a", "Dark", position = 100, duration = 3000)
        val show = Title(e.titleId, "Show")
        val a = Episode(e.episode, 1, 1, "")
        val s = Settings(activeId = 1).watchedTitle(e, show, a).watchedTitle(e.copy(episode = "b", position = 500), show, a.copy(id = "b"))
            .watchedTitle(e.copy(kind = Kind.Movies, episode = "", position = 2990), show, null)
        assertEquals(listOf("b"), s.continueWatching().map { it.episode })
    }
}

package app.aurora.core

import java.io.InputStream

/** Everything a playlist holds. Xtream catalogues are fetched on their own, later. */
class Loaded(val channels: List<Channel>, val movies: Catalogue? = null, val series: Catalogue? = null)

object Playlists {
    /** Downloads a playlist. [openFile] opens an M3U that is a file on the device. Blocks. */
    fun load(source: Source, openFile: (String) -> InputStream): Loaded {
        val loaded = when (val k = source.kind) {
            is SourceKind.Xtream -> Loaded(Xtream(k.server, k.username, k.password).liveChannels())
            is SourceKind.M3u -> {
                val entries = if (originOf(k.location) != null) {
                    Net.open(k.location) { M3u.parse(it.reader()) }
                } else {
                    openFile(k.location).use { M3u.parse(it.reader()) }
                }
                val split = Vod.split(entries)
                Loaded(split.live.mapIndexed { i, c -> if (c.number == 0) c.copy(number = i + 1) else c }, split.movies, split.series)
            }
        }
        val empty = loaded.channels.isEmpty() && loaded.movies?.titles.isNullOrEmpty() && loaded.series?.titles.isNullOrEmpty()
        if (empty) throw AuroraException("This playlist has no channels in it.")
        return loaded
    }
}

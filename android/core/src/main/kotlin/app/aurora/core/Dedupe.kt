package app.aurora.core

/** Spots the same channel listed several times ("Sport 1", "Sport 1 HD", "Sport 1 ᴿᴬᵂ"). */
object Dedupe {
    /** What identifies a channel, and the picture height its tags promise (0: none). */
    data class Identity(val key: String, val height: Int)

    private class Word(val text: String, val fancy: Boolean)

    /** Superscript and small capitals providers use for tags: "ᴿᴬᵂ ⁶⁰ᶠᵖˢ" reads as "raw 60fps". */
    private val plain: Map<Char, Char> = buildMap {
        val letters = listOf(
            "ᴬᵃᴀ" to 'a', "ᴮᵇʙ" to 'b', "ᶜᴄ" to 'c', "ᴰᵈᴅ" to 'd', "ᴱᵉᴇ" to 'e', "ᶠꜰ" to 'f', "ᴳᵍɢ" to 'g',
            "ᴴʰʜ" to 'h', "ᴵⁱɪ" to 'i', "ᴶʲᴊ" to 'j', "ᴷᵏᴋ" to 'k', "ᴸˡʟ" to 'l', "ᴹᵐᴍ" to 'm', "ᴺⁿɴ" to 'n',
            "ᴼᵒᴏ" to 'o', "ᴾᵖᴘ" to 'p', "ᴿʳʀ" to 'r', "ˢꜱ" to 's', "ᵀᵗᴛ" to 't', "ᵁᵘᴜ" to 'u', "ⱽᵛᴠ" to 'v',
            "ᵂʷᴡ" to 'w', "ˣ" to 'x', "ʸʏ" to 'y', "ᶻᴢ" to 'z', "⁺" to '+',
        )
        for ((from, to) in letters) for (c in from) put(c, to)
        "⁰¹²³⁴⁵⁶⁷⁸⁹".forEachIndexed { i, c -> put(c, '0' + i) }
    }

    private val tags: Map<String, Int> = buildMap {
        for (w in "4k uhd 2160p 2160 8k 3840p 3840 4320p ultra".split(' ')) put(w, 2160)
        for (w in "fhd 1080p 1080 1080i".split(' ')) put(w, 1080)
        for (w in "hd 720p 720 hdtv".split(' ')) put(w, 720)
        for (w in "sd 576p 576 480p 480".split(' ')) put(w, 480)
        for (w in "low lq mobile 360p 360".split(' ')) put(w, 360)
        val silent = "raw hq hevc h265 h264 265 264 fps hdr backup bk alt vip multi audio orig original direct source src x265"
        for (w in silent.split(' ')) put(w, 0)
    }

    /** The height a quality tag promises, 0 when it says nothing about it, null when it's no tag. */
    private fun tagHeight(word: String): Int? = tags[word]
        ?: 0.takeIf { word.endsWith("fps") && word.dropLast(3).all { it in '0'..'9' } }

    /** Words in plain lower-case letters. Runs of fancy letters stand apart: "SPORTᴿᴬᵂ" is two. */
    private fun words(name: String): List<Word> {
        val out = ArrayList<Word>()
        val cur = StringBuilder()
        var curFancy = false
        fun flush() {
            if (cur.isNotEmpty()) out += Word(cur.toString(), curFancy)
            cur.clear()
        }
        for (c in name) {
            val mapped = plain[c]
            val fancy = mapped != null
            val p = mapped ?: c
            val keep = p.isLetterOrDigit() || p == '+' || p == '&'
            // "+" is a word of its own: "TV+" and "TV +" are the same name.
            if ((p == '+') != cur.endsWith('+') || !keep || fancy != curFancy) flush()
            if (keep) {
                cur.append(p.lowercaseChar())
                curFancy = fancy
            }
        }
        flush()
        return out
    }

    /** The label before ":" or "|" ("MEO", "VO", "4K") and what follows it, if there is one. */
    private fun label(name: String): Pair<String, String>? {
        val t = name.trimStart()
        val end = t.indexOfFirst { it == ':' || it == '|' }
        if (end < 0) return null
        val label = t.substring(0, end).trim()
        val rest = t.substring(end + 1)
        val ok = label.length in 1..6 && rest.isNotBlank() &&
            label.all { it in 'A'..'Z' || it in '0'..'9' || it == '+' || it == '&' }
        return if (ok) label to rest else null
    }

    fun identity(rawName: String, region: String): Identity {
        var height = 0
        var name = rawName
        // Feed labels say nothing about which channel it is. Another country's code is kept, so
        // "US: FOX" never joins "PT: FOX".
        for (i in 0 until 3) {
            val (label, rest) = label(name) ?: break
            val prefix = Countries.prefixOf("$label:")
            if (prefix != null && !prefix.guess && prefix.code != region) break
            tagHeight(label.lowercase())?.let { height = maxOf(height, it) }
            name = rest
        }
        var ws = words(name)
        ws.firstOrNull()?.let { first ->
            if (Countries.prefixOf(first.text.uppercase())?.code == region) ws = ws.drop(1)
        }
        val kept = ArrayList<String>(ws.size)
        for (w in ws) {
            if (w.text == "&") continue
            val h = tagHeight(w.text)
            when {
                h != null -> height = maxOf(height, h)
                // Superscript words are always tags (feed names like ᴱᴼᴺ, ˢᵃᵗ).
                w.fancy -> Unit
                else -> kept += w.text
            }
        }
        // "Canal 11" is "11"; "Channel 5" is "5" (but a lone "Canal" stays).
        if (kept.size > 1 && kept[0] in setOf("canal", "channel", "kanal", "chaine")) kept.removeAt(0)
        // The whole name was tags ("HD"): don't merge it with anything.
        if (kept.isEmpty()) return Identity("$region:${name.lowercase()}", height)
        val joined = when (val j = foldAccents(kept.joinToString(""))) {
            "btv", "benficatv1" -> "benficatv"
            else -> j
        }
        return Identity("$region:$joined", height)
    }

    /** Rows like "##### SKY SPORTS #####" are headings, not channels. */
    fun isSeparator(name: String): Boolean {
        val t = name.trim()
        val marks = t.count { it in "#=-*~_•★▬━" }
        return listOf("###", "===", "---", "***").any(t::startsWith) || (t.isNotEmpty() && marks * 3 >= t.length)
    }

    /** Event slots that have nothing to play until the provider renames them. */
    fun isPlaceholder(name: String): Boolean =
        listOf("no event streaming", "no event live", "no live event", "no events now", "event offline")
            .any { name.contains(it, ignoreCase = true) }

    /** The name to show: no quality tags and no feed or country label ("VO: RTP 1 HD" is "RTP 1"). */
    fun shortName(name: String, merged: Boolean = true): String {
        var s = if (merged) displayName(name) else name.trim()
        for (i in 0 until 3) s = label(s)?.second ?: break
        return s.trim()
    }

    /** The name as written, without quality tags. */
    fun displayName(name: String): String {
        val out = ArrayList<String>()
        for (raw in name.split(' ', '\t').filter { it.isNotEmpty() }) {
            val ws = words(raw)
            if (ws.isNotEmpty() && ws.all { tagHeight(it.text) != null }) continue
            val plainPart = raw.filter { it !in plain }
            if (plainPart.isNotEmpty()) out += plainPart
        }
        // Separators left dangling at the end ("SPORT TV 1 |").
        while (out.isNotEmpty() && out.last().none { it.isLetterOrDigit() || it == '+' }) out.removeAt(out.lastIndex)
        return if (out.isEmpty()) name.trim() else out.joinToString(" ")
    }

    fun qualityLabel(height: Int): String? = when {
        height == 0 -> null
        height >= 2000 -> "4K"
        height >= 1000 -> "1080p"
        height >= 700 -> "720p"
        else -> "SD"
    }
}

private const val ACCENTED = "àáâãäåçèéêëìíîïñòóôõöùúûüýÿ"
private const val UNACCENTED = "aaaaaaceeeeiiiinooooouuuuyy"

/** Lower case without accents, for matching and search. */
fun foldAccents(s: String): String = buildString(s.length) {
    for (c in s) {
        val l = c.lowercaseChar()
        val i = if (l.code < 128) -1 else ACCENTED.indexOf(l)
        append(if (i >= 0) UNACCENTED[i] else l)
    }
}

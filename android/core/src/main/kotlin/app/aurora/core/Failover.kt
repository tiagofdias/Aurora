package app.aurora.core

/** Backup server addresses: which one to use when the current one stops answering. */
object Failover {
    /** An address that failed every check for this long is dropped. */
    const val DROP_AFTER_SECS = 3 * 24 * 3600L

    /** Checks one address and returns its response time in ms. Throws when it doesn't work. */
    fun probe(source: Source, origin: String): Long {
        val started = System.nanoTime()
        when (val k = source.kind) {
            is SourceKind.Xtream -> Xtream(origin, k.username, k.password).checkLogin(quick = true)
            is SourceKind.M3u -> {
                val url = source.origin?.let { swapOrigin(k.location, it, origin) }
                    ?: throw AuroraException("This playlist isn't on a server.")
                val head = Net.open(url, quick = true) { input ->
                    val buffer = ByteArray(64)
                    var n = 0
                    while (n < buffer.size) { val r = input.read(buffer, n, buffer.size - n); if (r < 0) break; n += r }
                    String(buffer, 0, n, Charsets.UTF_8)
                }
                if (!head.trimStart('\uFEFF', ' ', '\r', '\n').startsWith("#EXTM3U")) {
                    throw AuroraException("The server didn't send a playlist.")
                }
            }
        }
        return (System.nanoTime() - started) / 1_000_000
    }

    /**
     * Records a round of checks ([results]: response time in ms, or null when it failed) and moves to
     * the fastest working address when the current one is down. Never drops the address in use.
     */
    fun apply(source: Source, results: Map<String, Long?>, now: Long): Source {
        val health = source.health + results.map { (origin, ms) ->
            val old = source.health[origin]
            origin to if (ms != null) {
                ServerHealth(ok = true, ms = ms, checked = now)
            } else {
                val since = old?.takeIf { !it.ok && it.failingSince > 0 }?.failingSince ?: now
                ServerHealth(ok = false, ms = old?.ms ?: 0, checked = now, failingSince = since)
            }
        }
        var next = source.copy(health = health)
        val current = source.origin
        if (current != null && health[current]?.ok == false) {
            source.origins.filter { it != current && health[it]?.ok == true }.minByOrNull { health.getValue(it).ms }
                ?.let { next = next.switchedTo(it) }
        }
        if (health.values.any { it.ok }) {
            val dead = next.backups.filter { b ->
                health[b]?.let { !it.ok && now - it.failingSince >= DROP_AFTER_SECS } == true
            }
            next = next.copy(backups = next.backups - dead.toSet())
        }
        return next.copy(health = next.health.filterKeys { it in next.origins })
    }
}

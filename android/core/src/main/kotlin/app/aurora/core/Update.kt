package app.aurora.core

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A newer version of the app, as described by the small file published next to its APKs. */
@Serializable
data class Update(
    val code: Int,
    val version: String,
    /** What is new, one line each. */
    val notes: List<String> = emptyList(),
    /** By processor type, such as "arm64-v8a". */
    val files: Map<String, Apk>,
) {
    @Serializable
    data class Apk(/** Relative to the file that lists it. */ val name: String, val size: Long, val sha256: String)

    /** The APK for a device that runs these processor types, best first. */
    fun apkFor(abis: List<String>): Apk? = abis.firstNotNullOfOrNull(files::get)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(text: String): Update = json.decodeFromString(serializer(), text)

        /** Downloads [apk] to [to] and checks that it arrived whole. */
        fun download(feed: String, apk: Apk, to: File, progress: (Float) -> Unit) {
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            Net.open(feed.substringBeforeLast('/') + "/" + apk.name) { input ->
                to.outputStream().use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        progress((done.toFloat() / apk.size).coerceAtMost(1f))
                    }
                }
            }
            if (digest.digest().joinToString("") { "%02x".format(it) } != apk.sha256) {
                to.delete()
                throw AuroraException("The update didn't arrive whole. Try again.")
            }
        }
    }
}

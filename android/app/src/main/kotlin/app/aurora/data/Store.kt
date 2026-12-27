package app.aurora.data

import android.util.Log
import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream

/** JSON files in the app's private folder. Each write replaces the file whole or not at all. */
@OptIn(ExperimentalSerializationApi::class)
class Store(private val dir: File) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    fun <T> read(name: String, type: KSerializer<T>): T? = attempt(name) {
        file(name).takeIf { it.exists() }?.inputStream()?.buffered()?.use { json.decodeFromStream(type, it) }
    }

    fun <T> readList(name: String, item: KSerializer<T>): List<T>? = read(name, ListSerializer(item))

    fun <T> write(name: String, type: KSerializer<T>, value: T) {
        attempt(name) { replace(name) { out -> json.encodeToStream(type, value, out) } }
    }

    fun <T> writeList(name: String, item: KSerializer<T>, value: List<T>) = write(name, ListSerializer(item), value)

    fun text(name: String): String? = attempt(name) { file(name).takeIf { it.exists() }?.readText() }

    fun writeText(name: String, text: String) {
        attempt(name) { replace(name) { it.write(text.toByteArray()) } }
    }

    /** Unix seconds, 0 when there is no such file. */
    fun savedAt(name: String): Long = file(name).lastModified() / 1000

    fun delete(vararg names: String) = names.forEach { file(it).delete() }

    private fun file(name: String) = File(dir, name)

    private fun replace(name: String, write: (java.io.OutputStream) -> Unit) {
        val tmp = File(dir, "$name.tmp")
        tmp.outputStream().buffered().use(write)
        if (!tmp.renameTo(file(name))) throw java.io.IOException("could not replace $name")
    }

    private fun <T> attempt(name: String, block: () -> T?): T? = try {
        block()
    } catch (e: Exception) {
        Log.w("Aurora", "$name: $e")
        null
    }
}

package app.aurora.core

import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

/** A failure with a message written for the person using the app. */
class AuroraException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** One shared HTTP client for playlists, guides and posters. */
object Net {
    const val USER_AGENT = "AuroraIPTV/1.0"

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val r = chain.request()
            chain.proceed(if (r.header("User-Agent") == null) r.newBuilder().header("User-Agent", USER_AGENT).build() else r)
        }
        .build()

    private val quickClient = client.newBuilder().readTimeout(10, TimeUnit.SECONDS).callTimeout(12, TimeUnit.SECONDS).build()

    /** Opens [url] and hands its body to [read]. Failures become an [AuroraException]. */
    fun <T> open(url: String, quick: Boolean = false, read: (InputStream) -> T): T {
        val host = hostOf(url)
        try {
            val request = Request.Builder().url(url.trim()).build()
            (if (quick) quickClient else client).newCall(request).execute().use { r ->
                when {
                    r.isSuccessful -> return read(r.body.byteStream())
                    r.code == 401 || r.code == 403 ->
                        throw AuroraException("$host refused access. Check the username and password.")
                    r.code == 404 -> throw AuroraException("$host has nothing at that address. Check the link.")
                    else -> throw AuroraException("$host answered with an error (${r.code}). Try again in a moment.")
                }
            }
        } catch (e: AuroraException) {
            throw e
        } catch (e: UnknownHostException) {
            throw AuroraException("Couldn't find $host. Check the address and your connection.", e)
        } catch (e: ConnectException) {
            throw AuroraException("Couldn't reach $host. Check the address and your connection.", e)
        } catch (e: SocketTimeoutException) {
            throw AuroraException("$host took too long to answer. Try again in a moment.", e)
        } catch (e: IllegalArgumentException) {
            throw AuroraException("$host doesn't look like a valid address.", e)
        } catch (e: IOException) {
            throw AuroraException("The connection to $host was interrupted. Try again.", e)
        }
    }

    fun text(url: String, quick: Boolean = false): String = open(url, quick) { it.reader().readText() }
}

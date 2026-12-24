package dev.sharetocapacities.core

import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface Download {
    data class Page(val html: String, val finalUrl: String) : Download

    /** Trying again will not help: an error status, not a text page, or too large. */
    data object Unreadable : Download

    /** The page does not exist (404 or 410). */
    data object Gone : Download

    /** A network or server problem that may pass. */
    data object Unavailable : Download
}

class Downloader(
    private val maxBytes: Long = 5L * 1024 * 1024,
    client: OkHttpClient = OkHttpClient(),
) {
    private val client = client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()

    suspend fun get(url: String): Download = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml;q=0.9,text/plain;q=0.8")
                .build()
            client.newCall(request).execute().use { response ->
                if (response.code == 404 || response.code == 410) return@use Download.Gone
                if (!response.isSuccessful) {
                    val temporary = response.code >= 500 || response.code == 408 || response.code == 429
                    return@use if (temporary) Download.Unavailable else Download.Unreadable
                }
                val type = response.body.contentType()
                val mime = type?.let { "${it.type}/${it.subtype}" }
                if (mime != null && mime !in TEXT_TYPES) return@use Download.Unreadable
                val bytes = response.bytesUpTo(maxBytes) ?: return@use Download.Unreadable
                val charset = type?.charset() ?: declaredCharset(bytes) ?: Charsets.UTF_8
                var text = String(bytes, charset)
                if (mime == "text/plain") text = "<pre>" + text.replace("&", "&amp;").replace("<", "&lt;") + "</pre>"
                Download.Page(text, response.request.url.toString())
            }
        } catch (e: IOException) {
            Download.Unavailable
        }
    }

    private fun declaredCharset(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val name = Regex("""<meta[^>]+charset\s*=\s*["']?([\w:.-]+)""", RegexOption.IGNORE_CASE)
            .find(head)?.groupValues?.get(1) ?: return null
        return runCatching { Charset.forName(name) }.getOrNull()
    }

    private companion object {
        val TEXT_TYPES = setOf("text/html", "application/xhtml+xml", "text/plain")
        const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Mobile Safari/537.36"
    }
}
